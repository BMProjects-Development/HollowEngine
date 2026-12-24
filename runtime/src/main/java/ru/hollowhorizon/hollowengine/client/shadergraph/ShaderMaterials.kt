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
import java.io.File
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
        // Eager entries are immutable after publication. Unlisted files may be requested by both
        // the IDE frame builder and the render thread, including simultaneous cache misses.
        val files = mutableMapOf<String, Result<SlangFile>>()
        val unlisted = ConcurrentHashMap<String, Result<SlangFile>>()
        val functions = linkedMapOf<String, ShaderFunction>()

        fun index(location: String, source: String) {
            if (!isShaderFunctionAsset(location)) {
                if (location.endsWith(".slang")) unlisted[location] = Result.success(SlangFile(source))
            } else if (location.endsWith(FUNCTION_EXTENSION)) {
                functions[location] = graphFunction(location, readFunctionGraph(source))
            } else {
                val file = SlangFile(source)
                files[location] = Result.success(file)
                for (function in slangFunctions(location, file)) functions[function.kind.id] = function
            }
        }

        fun tryIndex(location: String, load: () -> String) {
            try {
                index(location, load())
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
    private val exportSources = ThreadLocal<Sources>()
    private val sources get() = exportSources.get() ?: catalog.sources
    internal val functions: Map<String, ShaderFunction> get() = sources.functions

    /** Resolve dependencies from the files being packed, without mutating the live render catalog. */
    internal fun bakeAssets(files: Sequence<Pair<String, File>>): Map<String, String> {
        val materials = mutableListOf<File>()
        val local = Sources()
        for ((path, file) in files) {
            val location = locationOf(path)
            when {
                isGraph(path) -> materials += file
                isShaderFunctionAsset(location) || path.endsWith(".slang") -> try {
                    require(ResourceLocation.tryParse(location) != null) { "Invalid shader resource: $location" }
                    local.index(location, file.inputStream().use(::readShaderSource))
                } catch (e: Exception) {
                    throw IllegalArgumentException("Cannot index $file: ${e.message}", e)
                }
            }
        }
        exportSources.set(local)
        try {
            return buildMap {
                for (file in materials) {
                    try {
                        putAll(SlangCompiler.bake(ShaderGraphFormat.readMaterial(file.readText())))
                    } catch (e: Exception) {
                        throw IllegalArgumentException("Cannot compile $file: ${e.message}", e)
                    }
                }
            }
        } finally {
            exportSources.remove()
        }
    }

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

    internal fun compiledStage(path: String): String? {
        val resource = catalog.manager?.getResource(ResourceLocation.fromNamespaceAndPath("hollowengine", path))
        val stream = resource?.orElse(null)?.open() ?: javaClass.getResourceAsStream("/assets/hollowengine/$path")
        return stream?.bufferedReader()?.use { it.readText() }
    }

    internal fun clear() {
        SlangCompiler.clear()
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
            sources.tryIndex(id.toString()) { resource.open().use(::readShaderSource) }
        }
        catalog = Catalog(manager, buildMap {
            for ((id, resource) in manager.listResources("materials") { isGraph(it.path) }) {
                parse(id, resource)?.let { put(id.toString(), it) }
            }
        }, sources)
    }

    internal fun changed(location: String, graph: ShaderGraph?) {
        assetsChanged(emptyMap(), mapOf(location to graph))
    }

    fun read(location: String): ShaderGraph? = catalog.read(location)

    internal fun slangFile(location: String): Result<SlangFile> {
        val current = catalog
        val exporting = exportSources.get()
        val source = exporting ?: current.sources
        return source.files[location] ?: source.unlisted.computeIfAbsent(location) {
            runCatching {
                require(exporting == null) { "Missing Slang resource in export: $location" }
                require(location.endsWith(".slang")) { "Expected a .slang file" }
                SlangFile(readSource(location, current.manager))
            }
        }
    }

    internal fun moduleSource(location: String): String? = sources.files[location]?.getOrNull()?.source

    /** Assemble a node's private namespace in dependency order, with diamond imports included once. */
    internal fun slangSource(location: String): String {
        val root = slangFile(location).getOrThrow()
        if (root.imports.isEmpty()) return root.source
        val modules = sources.files
        val visiting = linkedSetOf<String>()
        val emitted = mutableSetOf<String>()
        val result = StringBuilder()
        fun appendModule(id: String, file: SlangFile) {
            if (id in emitted) return
            require(visiting.add(id)) { "Cyclic Slang import: $id" }
            require(visiting.size <= 64) { "Too many nested imports in $location" }
            for (dependency in file.imports) {
                val path = dependency.location
                val imported = requireNotNull(modules[path]?.getOrNull()) { "Unknown Slang module $path" }
                appendModule(path, imported)
            }
            visiting.remove(id)
            emitted += id
            result.appendLine(file.withoutImports())
            require(result.length <= 1024 * 1024) { "Slang module exceeds 1 MiB: $location" }
        }
        appendModule(location, root)
        return result.toString()
    }

    internal fun slangChanged(location: String, savedSource: String? = null, removed: Boolean = false): Set<String> {
        val text = if (removed) null else runCatching {
            savedSource?.byteInputStream()?.use(::readShaderSource) ?: readSource(location, catalog.manager)
        }.onFailure { HollowEngine.LOGGER.warn("Could not read {}: {}", location, it.message) }.getOrNull()
        return assetsChanged(mapOf(location to text), emptyMap())
    }

    private fun affectedMaterials(changedSources: Set<String>): Set<String> {
        if (changedSources.isEmpty()) return emptySet()
        val dirty = changedSources.toMutableSet()
        fun dependsOnChange(graph: ShaderGraph) = graph.nodes.any { node ->
            node.type in dirty || node.type.substringBeforeLast('/') in dirty ||
                node.type == ShaderNodeLibrary.SLANG_FILE && node.slangLocation in dirty
        }
        val dependencies = catalog.sources.files + catalog.sources.unlisted
        do {
            val size = dirty.size
            for ((path, file) in dependencies) {
                if (file.getOrNull()?.imports?.any { it.location in dirty } == true) dirty += path
            }
            for (function in catalog.sources.functions.values) {
                if (function.graph != null && dependsOnChange(function.graph)) dirty += function.location
            }
        } while (dirty.size != size)
        return cache.filterValues { it != null && dependsOnChange(it.graph) }.keys
    }

    /** Publish a local file operation once, invalidating callers against the previous dependency graph. */
    internal fun assetsChanged(changes: Map<String, String?>, materials: Map<String, ShaderGraph?>): Set<String> {
        val affected = materials.keys + affectedMaterials(changes.keys)
        affected.forEach { cache.remove(it)?.close() }
        reported.removeAll { it.first in affected }
        val retained = if (changes.isEmpty()) catalog.sources else Sources().apply {
            catalog.sources.files.filterTo(files) { it.key !in changes }
            catalog.sources.unlisted.filterTo(unlisted) { it.key !in changes }
            catalog.sources.functions.filterTo(functions) { it.value.location !in changes }
            for ((location, source) in changes) if (source != null) tryIndex(location) { source }
        }
        val updated = if (materials.isEmpty()) graphs else graphs.toMutableMap().apply {
            for ((location, graph) in materials) {
                if (graph == null) remove(location) else put(location, graph)
            }
        }
        catalog = Catalog(catalog.manager, updated, retained)
        return affected
    }

    private fun readSource(location: String, manager: ResourceManager?): String {
        val id = ResourceLocation.tryParse(location)
        require(id != null && (id.path.endsWith(".slang") || id.path.endsWith(FUNCTION_EXTENSION)) && ".." !in id.path && !id.path.startsWith('/')) {
            "Invalid Slang resource: $location"
        }
        val stream = if (manager != null) manager.getResource(id).orElse(null)?.open()
        else javaClass.getResourceAsStream("/assets/${id.namespace}/${id.path}")
        return requireNotNull(stream) { "Missing Slang resource: $location" }.use(::readShaderSource)
    }

    internal fun readShaderSource(stream: java.io.InputStream): String {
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
            name, json, mapOf("vsh" to sources.vertex, "fsh" to sources.fragment), format, code.constants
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
