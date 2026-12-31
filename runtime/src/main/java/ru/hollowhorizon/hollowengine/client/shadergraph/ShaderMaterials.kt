package ru.hollowhorizon.hollowengine.client.shadergraph

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import net.minecraft.client.renderer.ShaderInstance
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderInput.*
import ru.hollowhorizon.hollowengine.common.events.ClientEvent
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.events.factory.EventHandler
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.DirectoryAssetSource
import ru.hollowhorizon.hollowengine.common.files.EngineAssets

/** Sent on the render thread after publication. A null set denotes a complete resource reload. */
class ShaderGraphsChangedEvent(val paths: Set<String>?) : ClientEvent {
    companion object : EventHandler<ShaderGraphsChangedEvent>()
}

internal class ShaderGraphCatalog(
    val graphs: Map<String, ShaderGraph>,
    previous: ShaderGraphCatalog? = null,
    invalidated: Set<String> = graphs.keys,
    val programVersion: Any = Any(),
) {
    val version = Any()

    private val analyses: Map<String, Lazy<Result<ShaderGraphCode>>> = graphs.mapValues { (path, graph) ->
        previous?.analyses?.get(path)?.takeIf { path !in invalidated && it.isInitialized() }
            ?: lazy { runCatching { ShaderGraphCompiler.compile(graph, lookup = ::read) } }
    }

    private val volumes: Map<String, Lazy<Result<ShaderGraphCode>>> = graphs.filterValues { it.hasVolume }.mapValues { (path, graph) ->
        previous?.volumes?.get(path)?.takeIf { path !in invalidated && it.isInitialized() }
            ?: lazy { runCatching { ShaderGraphCompiler.compileVolume(graph, lookup = ::read) } }
    }

    val displaced = graphs.filterValues { it.hasSurface && it.hasVertexOffset() }.keys
    val volumetric get() = volumes.keys

    fun read(path: String) = graphs[canonical(path)]
    fun analysis(path: String) = analyses[canonical(path)]?.value
    fun volume(path: String) = volumes[canonical(path)]?.value

    private val callers = buildMap<String, MutableSet<String>> {
        for ((path, graph) in graphs) {
            for (dependency in graph.functionPaths) getOrPut(canonical(dependency)) { linkedSetOf() }.add(path)
        }
    }

    /** Keep references to missing functions so adding one repairs its previously invalid callers. */
    fun affected(paths: Set<String>): Set<String> = buildSet {
        val pending = ArrayDeque(paths)
        while (pending.isNotEmpty()) {
            val path = pending.removeFirst()
            if (add(path)) callers[path]?.let(pending::addAll)
        }
    }
}

internal fun canonical(path: String): String = CompanionMeta.expandHashReference(path) ?: path

/** Immutable resource declarations for the IDE and styles. Only the render thread owns programs. */
object ShaderMaterials {
    private class Compiled(val graph: ShaderGraph, val code: ShaderGraphCode) {
        val programs = mutableMapOf<String, ShaderInstance?>()
        fun close() = programs.values.filterNotNull().forEach(ShaderInstance::close)
    }

    private fun load(id: ResourceLocation): ShaderGraph? = try {
        EngineAssets.readBytes(id, LogicalSide.CLIENT)?.let { ShaderGraphFormat.read(it.decodeToString(), id.path) }
    } catch (e: Exception) {
        HollowEngine.LOGGER.warn("Could not read shader graph {}", id, e)
        null
    }

    private var catalog by mutableStateOf(ShaderGraphCatalog(emptyMap()))
    private val projectPaths = mutableSetOf<ResourceLocation>()
    internal val version: Any get() = catalog.version
    internal val programVersion: Any get() = catalog.programVersion
    val graphs get() = catalog.graphs
    internal val displaced get() = catalog.displaced
    internal val volumetric get() = catalog.volumetric
    private val cache = mutableMapOf<String, Compiled?>()
    private val reported = mutableSetOf<Pair<String, String>>()
    private var builds = 0L
    private val unsafe = Regex("[^a-z0-9_]")
    private val Identity = listOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

    fun isGraph(location: String, target: ShaderTarget? = null): Boolean =
        if (target == null) ShaderTarget.fromPath(location) != null else location.endsWith(target.extension, true)
    fun locationOf(path: String) = path.substringAfter("assets/").replaceFirst("/", ":")

    private var maskProgram: Result<ShaderInstance>? = null

    internal fun filterMaskProgram(): ShaderInstance? {
        maskProgram?.let { return it.getOrNull() }
        val name = programName("filter_mask", "post")
        val stage = ShaderGraphPrograms.stage(name)
        val format = DefaultVertexFormat.POSITION_TEX
        val uniforms = listOf("SourceRect" to 4, "LogicalSize" to 2, "MaskParams" to 4,
            "Channel" to 4, "Limits" to 2, "SourceOpaque" to 1).map { (key, width) ->
            ShaderGraphUniform(key, "float", List(width) { 0f })
        }
        val json = ShaderGraphPrograms.json(stage, stage, format.elementAttributeNames,
            listOf("Source", "Filtered", "Weight"), uniforms)
        val stages = mapOf("vsh" to requireNotNull(ShaderGraphTemplates.POST.vertexSource),
            "fsh" to ShaderGraphTemplates.filterMaskFragment)
        return ShaderGraphPrograms.create(name, json, stages, format).also { maskProgram = it }.getOrNull()
    }

    fun reload() {
        maskProgram?.getOrNull()?.close()
        maskProgram = null
        WorldPostInputs.clear()
        cache.values.filterNotNull().forEach(Compiled::close)
        cache.clear()
        reported.clear()
        projectPaths.clear()
        projectPaths += projectGraphs()
        catalog = ShaderGraphCatalog(buildMap {
            for (id in EngineAssets.list(LogicalSide.CLIENT) { isGraph(it.path) }) {
                load(id)?.let { put(id.toString(), it) }
            }
        })
        ShaderGraphsChangedEvent.post(ShaderGraphsChangedEvent(null))
    }

    private val project get() = DirectoryAssetSource("project", EngineAssets.projectAssetsRoot)
    private fun projectGraphs() = project.list { isGraph(it.path) }

    /** A directory operation or external edit can introduce and remove many functions together. */
    internal fun refreshProject() {
        if (!RenderSystem.isOnRenderThread()) {
            RenderSystem.recordRenderCall { refreshProject() }
            return
        }
        val next = projectGraphs()
        refresh(projectPaths + next)
    }

    internal fun refresh(locations: Collection<ResourceLocation>) {
        if (locations.isEmpty()) return
        val source = project
        for (location in locations) {
            if (source.exists(location)) projectPaths += location else projectPaths -= location
        }
        publish(locations.associate { it.toString() to load(it) })
    }

    internal fun changed(location: String, graph: ShaderGraph?) {
        require(graph == null || isGraph(location, graph.target)) { "Graph type does not match $location" }
        publish(mapOf(location to graph))
    }

    private fun publish(changes: Map<String, ShaderGraph?>) {
        val previous = catalog
        val changed = changes.filter { (path, graph) -> graph != previous.graphs[path] }
        if (changed.isEmpty()) return
        val codeChanges = changed.filter { (path, next) -> next == null || !next.sameProgram(previous.graphs[path]) }
        val affected = previous.affected(codeChanges.keys)
        val invalidated = if (codeChanges.size == changed.size) affected else previous.affected(changed.keys)
        val updated = previous.graphs.toMutableMap()
        for ((path, graph) in changed) {
            if (graph == null) updated.remove(path) else updated[path] = graph
        }
        for (path in affected) cache.remove(path)?.close()
        reported.removeAll { it.first in affected }
        catalog = ShaderGraphCatalog(updated, previous, invalidated, if (affected.isEmpty()) previous.programVersion else Any())
        if (affected.isNotEmpty()) ShaderGraphsChangedEvent.post(ShaderGraphsChangedEvent(affected))
    }

    fun read(location: String): ShaderGraph? = catalog.read(location)

    internal fun inspect(location: String): ShaderGraphCode? = catalog.analysis(location)?.getOrNull()
    internal fun inspectVolume(location: String): ShaderGraphCode? = catalog.volume(location)?.getOrNull()

    internal fun supportsUi(location: String): Boolean =
        isGraph(location, ShaderTarget.POST) && inspect(location)?.let {
            it.diagnostics.isEmpty() && NODE_POSITION !in it.inputs
        } == true

    internal fun warn(location: String, message: String) {
        if (reported.add(location to message)) HollowEngine.LOGGER.warn("Material {}: {}", location, message)
    }

    private fun compiled(path: String): Compiled? {
        val location = canonical(path)
        if (cache.containsKey(location)) return cache[location]
        val entry = try {
            val current = catalog
            current.read(location)?.let { graph ->
                Compiled(graph, checkNotNull(current.analysis(location)).getOrThrow())
            }.also {
                if (it == null) warn(location, "Material unavailable")
                else if (it.code.diagnostics.isNotEmpty()) warn(location, it.code.diagnostics.joinToString())
            }
        } catch (failure: Exception) {
            warn(location, failure.message ?: "Compilation failed")
            null
        }
        cache[location] = entry
        return entry
    }

    internal fun code(location: String): ShaderGraphCode? = compiled(location)?.code

    internal fun program(
        location: String, target: ShaderTarget, template: String,
        build: (ShaderGraph, ShaderGraphCode) -> ShaderInstance?,
    ): ShaderInstance? {
        val entry = compiled(location) ?: return null
        if (entry.graph.target != target) {
            warn(location, "Expected $target, got ${entry.graph.target}")
            return null
        }
        if (target == ShaderTarget.SURFACE && !entry.graph.hasSurface) return null
        if (entry.code.diagnostics.isNotEmpty()) return null
        if (template !in entry.programs) entry.programs[template] = runCatching { build(entry.graph, entry.code) }
            .onFailure { warn(location, it.message ?: "Program creation failed") }.getOrNull()
        return entry.programs[template]
    }

    internal fun programName(location: String, kind: String): String =
        "material_${location.lowercase().replace(unsafe, "_")}_${kind.lowercase()}_${++builds}"

    fun postProgram(location: String): ShaderInstance? = program(location, ShaderTarget.POST, "post") { _, code ->
        buildPost(location, code)
    }

    private fun buildPost(location: String, code: ShaderGraphCode): ShaderInstance? {
        if (code.outputs.isEmpty()) return null
        val sources = ShaderGraphTemplates.post(code)
        val name = programName(location, "post")
        val stage = ShaderGraphPrograms.stage(name)
        val format = DefaultVertexFormat.POSITION_TEX
        val inputs = code.inputs
        val json = ShaderGraphPrograms.json(
            vertex = stage,
            fragment = stage,
            attributes = format.elementAttributeNames,
            samplers = buildList {
                if (inputs.needsSource) add("Source")
                if (SCENE_COLOR in inputs) add("SceneColor")
                if (inputs.any { it in depthInputs }) add("SceneDepth")
                addAll(ShaderGraphPrograms.propertySamplers(code.properties))
            },
            uniforms = buildList {
                fun matrix(name: String) = add(ShaderGraphUniform(name, "matrix4x4", Identity))
                fun uniform(name: String, vararg values: Float) = add(ShaderGraphUniform(name, "float", values.toList()))
                if (SCENE_DEPTH in inputs) matrix("SceneProjMat")
                if (inputs.needsPosition) matrix("InvViewProjMat")
                if (SCREEN_PROJECTION in inputs) matrix("ViewProjMat")
                if (inputs.needsPosition || SCREEN_PROJECTION in inputs) uniform("ViewEye", 0f, 0f, 0f)
                if (NODE_POSITION in inputs) uniform("NodeOffset", 0f, 0f, 0f)
                if (TIME in inputs) uniform("ShaderTime", 0f)
                if (inputs.needsScreen) matrix("SourceToScreen")
                if (RESOLUTION in inputs || TEXEL_SIZE in inputs || PIXEL_SCALE in inputs) uniform("SourceSize", 1f, 1f)
                if (LOGICAL_SIZE in inputs || PIXEL_SCALE in inputs) uniform("LogicalSize", 1f, 1f)
                if (UV in inputs || TEXTURE_UV in inputs || inputs.needsScreen || inputs.needsSource) {
                    uniform("SourceRect", 0f, 0f, 1f, 1f)
                }
                uniform("Premultiplied", 0f)
                if (inputs.needsSource) uniform("SourceOpaque", 0f)
                addAll(ShaderGraphPrograms.propertyUniforms(code.properties))
            },
        )
        return ShaderGraphPrograms.create(
            name, json, mapOf("vsh" to sources.vertex, "fsh" to sources.fragment), format
        ).getOrThrow()
    }
}

internal fun ShaderGraphProperty.defaultLiteral(): String = when (type) {
    ShaderType.TEXTURE -> "image(\"$texture\")"
    ShaderType.FLOAT -> defaults().first().toString()
    else -> defaults().joinToString(", ", "${type.glsl}(", ")")
}

internal fun ShaderGraphProperty.defaults(): List<Float> =
    List(type.width) { default.getOrElse(it) { default.lastOrNull() ?: 0f } }

/** Canvas layout, labels and preview controls never participate in a linked program. */
internal fun ShaderGraph.sameProgram(previous: ShaderGraph?, forPreview: Boolean = false): Boolean {
    if (previous == null || target != previous.target || state != previous.state || links != previous.links ||
        properties.size != previous.properties.size || nodes.size != previous.nodes.size) return false
    if (forPreview && preview != previous.preview) return false
    for (i in properties.indices) {
        val old = previous.properties[i]
        val next = properties[i]
        if (old === next) continue
        if (old.name != next.name || old.type != next.type || old.default != next.default ||
            old.texture != next.texture || old.conditions != next.conditions) return false
    }
    fun List<ShaderSocket>.matches(other: List<ShaderSocket>): Boolean {
        if (this === other) return true
        if (size != other.size) return false
        return indices.all { i ->
            val a = this[i]
            val b = other[i]
            a === b || (a.name == b.name && a.type == b.type && a.default == b.default && a.optional == b.optional &&
                (!forPreview || a.label == b.label) && a.fields.matches(b.fields))
        }
    }
    return nodes.indices.all { i ->
        val old = previous.nodes[i]
        val next = nodes[i]
        old === next || (old.id == next.id && old.type == next.type && old.values == next.values && old.options == next.options &&
            (!forPreview || old.preview == next.preview) && old.fields.matches(next.fields) && old.results.matches(next.results))
    }
}
