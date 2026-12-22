package ru.hollowhorizon.hollowengine.client.shadergraph

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import net.minecraft.client.renderer.ShaderInstance
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.Resource
import net.minecraft.server.packs.resources.ResourceManager
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderInput.*
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap

/** Immutable resource declarations for the IDE and styles. Only the render thread owns programs. */
object ShaderMaterials {
    private class Compiled(val graph: ShaderGraph) {
        val code = ShaderGraphCompiler.compile(graph)
        val programs = mutableMapOf<String, ShaderInstance?>()
        fun close() = programs.values.filterNotNull().forEach(ShaderInstance::close)
    }

    private class Sources {
        val files = ConcurrentHashMap<String, Result<SlangFile>>()
        val functions = linkedMapOf<String, ShaderFunction>()

        fun index(location: String, load: () -> String) {
            if (!isShaderFunctionAsset(location)) return
            try {
                val source = load()
                if (location.endsWith(FUNCTION_EXTENSION)) {
                    functions[location] = graphFunction(location, readFunctionGraph(source))
                } else {
                    val file = SlangFile(source)
                    files[location] = Result.success(file)
                    for (function in slangFunctions(location, file)) functions[function.kind.id] = function
                }
            } catch (failure: Exception) {
                HollowEngine.LOGGER.warn("Could not index shader functions in {}: {}", location, failure.message)
            }
        }
    }

    private class Catalog(
        val manager: ResourceManager?,
        val listed: Map<String, ShaderGraph>,
        val sources: Sources = Sources(),
    ) {
        private val extra = ConcurrentHashMap<String, Optional<ShaderGraph>>()

        fun read(path: String): ShaderGraph? {
            listed[path]?.let { return it }
            if (manager == null || !isGraph(path) || path.substringAfter(':').startsWith("materials/")) return null
            return extra.computeIfAbsent(path) { key ->
                Optional.ofNullable(ResourceLocation.tryParse(key)?.let { id ->
                    manager.getResource(id).orElse(null)?.let { parse(id, it) }
                })
            }.orElse(null)
        }
    }

    private fun parse(id: ResourceLocation, resource: Resource): ShaderGraph? = try {
        resource.openAsReader().use { ShaderGraphFormat.readMaterial(it.readText()) }
    } catch (e: Exception) {
        HollowEngine.LOGGER.warn("Could not read material {}", id, e)
        null
    }

    private var catalog by mutableStateOf(Catalog(null, emptyMap()))
    internal val version: Any get() = catalog
    internal val slangVersion: Any get() = catalog.sources
    internal val functions: Map<String, ShaderFunction> get() = catalog.sources.functions
    val graphs get() = catalog.listed
    private val cache = mutableMapOf<String, Compiled?>()
    private val reported = mutableSetOf<Pair<String, String>>()
    private var builds = 0L
    private val unsafe = Regex("[^a-z0-9_]")
    private val Identity = listOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

    fun isGraph(location: String) = location.endsWith(ShaderGraph.EXTENSION)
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

    internal fun clear() {
        maskProgram?.getOrNull()?.close()
        maskProgram = null
        WorldPostInputs.clear()
        cache.values.filterNotNull().forEach(Compiled::close)
        cache.clear()
        reported.clear()
        catalog = Catalog(null, emptyMap())
    }

    fun reload(manager: ResourceManager) {
        clear()
        val sources = Sources()
        for ((id, resource) in manager.listResources("shaders") { isShaderFunctionAsset(it.path) }) {
            sources.index(id.toString()) { resource.open().use { readText(it) } }
        }
        catalog = Catalog(manager, buildMap {
            for ((id, resource) in manager.listResources("materials") { isGraph(it.path) }) {
                parse(id, resource)?.let { put(id.toString(), it) }
            }
        }, sources)
    }

    internal fun changed(location: String, graph: ShaderGraph?) {
        cache.remove(location)?.close()
        reported.removeAll { it.first == location }
        catalog = Catalog(catalog.manager, if (graph == null) graphs - location else graphs + (location to graph), catalog.sources)
    }

    fun read(location: String): ShaderGraph? = catalog.read(location)

    internal fun slangFile(location: String): Result<SlangFile> {
        val current = catalog
        return current.sources.files.computeIfAbsent(location) {
            runCatching {
                require(location.endsWith(".slang")) { "Expected a .slang file" }
                SlangFile(readSource(location, current.manager))
            }
        }
    }

    internal fun slangSource(location: String): String = slangFile(location).getOrThrow().source

    /** Run on the render thread after a local source save. */
    internal fun slangChanged(location: String, savedSource: String? = null, removed: Boolean = false): Set<String> {
        val dirty = mutableSetOf(location)
        fun dependsOnChange(graph: ShaderGraph) = graph.nodes.any { node ->
            node.type in dirty || node.type.startsWith("$location/") ||
                node.type == ShaderNodeLibrary.SLANG_FILE && node.slangLocation == location
        }
        do {
            val size = dirty.size
            for (function in functions.values) {
                if (function.graph != null && dependsOnChange(function.graph)) dirty += function.location
            }
        } while (dirty.size != size)
        val affected = cache.filterValues { it != null && dependsOnChange(it.graph) }.keys.toSet()
        affected.forEach { cache.remove(it)?.close() }
        reported.removeAll { it.first in affected }
        val retained = Sources()
        retained.files.putAll(catalog.sources.files)
        retained.files.remove(location)
        retained.functions.putAll(functions.filterValues { it.location != location })
        if (savedSource != null && location.endsWith(".slang") && !isShaderFunctionAsset(location)) {
            retained.files[location] = Result.success(SlangFile(savedSource))
        }
        if (!removed) retained.index(location) { savedSource ?: readSource(location, catalog.manager) }
        catalog = Catalog(catalog.manager, graphs, retained)
        return affected
    }

    private fun readSource(location: String, manager: ResourceManager?): String {
        val id = ResourceLocation.tryParse(location)
        require(id != null && (id.path.endsWith(".slang") || id.path.endsWith(FUNCTION_EXTENSION)) && ".." !in id.path && !id.path.startsWith('/')) {
            "Invalid Slang resource: $location"
        }
        val stream = if (manager != null) manager.getResource(id).orElse(null)?.open()
        else javaClass.getResourceAsStream("/assets/${id.namespace}/${id.path}")
        return requireNotNull(stream) { "Missing Slang resource: $location" }.use { readText(it) }
    }

    private fun readText(stream: java.io.InputStream): String {
        val bytes = stream.readNBytes(256 * 1024 + 1)
        require(bytes.size <= 256 * 1024) { "Shader source exceeds 256 KiB" }
        return bytes.decodeToString(throwOnInvalidSequence = true)
    }

    internal fun warn(location: String, message: String) {
        if (reported.add(location to message)) HollowEngine.LOGGER.warn("Material {}: {}", location, message)
    }

    private fun compiled(location: String): Compiled? {
        if (cache.containsKey(location)) return cache[location]
        val entry = try {
            read(location)?.let(::Compiled).also {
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
        if (entry.code.diagnostics.isNotEmpty()) return null
        if (template !in entry.programs) entry.programs[template] = runCatching { build(entry.graph, entry.code) }
            .onFailure { warn(location, it.message ?: "Program creation failed") }.getOrNull()
        return entry.programs[template]
    }

    internal fun programName(location: String, kind: String): String =
        "material_${location.lowercase().replace(unsafe, "_")}_${kind.lowercase()}_${++builds}"

    fun postProgram(location: String): ShaderInstance? = program(location, ShaderTarget.POST, "post") { graph, code ->
        buildPost(location, graph, code)
    }

    private fun buildPost(location: String, graph: ShaderGraph, code: ShaderGraphCode): ShaderInstance? {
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
                addAll(ShaderGraphPrograms.propertySamplers(graph.properties))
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
                addAll(ShaderGraphPrograms.propertyUniforms(graph.properties))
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
