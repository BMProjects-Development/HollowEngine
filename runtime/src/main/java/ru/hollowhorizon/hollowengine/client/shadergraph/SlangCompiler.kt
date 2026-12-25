package ru.hollowhorizon.hollowengine.client.shadergraph

import ru.hollowhorizon.hollowengine.common.addons.HollowAddonManager
import java.security.MessageDigest
import java.util.HexFormat
import java.util.ServiceLoader

/** Supplied by the SDK addon, or by the build's tooling classpath. */
fun interface SlangBackend {
    fun glsl(source: String, vertex: Boolean): String
}

internal object SlangCompiler {
    private val tooling by lazy { ServiceLoader.load(SlangBackend::class.java, javaClass.classLoader).firstOrNull() }
    private val cache = LinkedHashMap<String, String>(32, 0.75f, true)
    private const val MEMORY_ENTRIES = 128

    internal fun stagePath(source: String, vertex: Boolean): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(source.toByteArray())
        val suffix = if (vertex) "vert" else "frag"
        return "shaders/compiled/${HexFormat.of().formatHex(hash)}.$suffix.glsl"
    }

    // Export can run alongside editor previews. Capture only stages used by this export.
    private val exporting = ThreadLocal<MutableMap<String, String>>()

    fun bake(graph: ShaderGraph): Map<String, String> {
        val stages = mutableMapOf<String, String>()
        exporting.set(stages)
        try {
            val code = ShaderGraphCompiler.compile(graph)
            require(code.diagnostics.isEmpty()) { code.diagnostics.joinToString() }
            when (graph.target) {
                ShaderTarget.SURFACE -> ShaderGraphTemplates.surface(code, ShaderGraphTemplates.MESH)
                ShaderTarget.POST -> ShaderGraphTemplates.post(code)
            }
            return stages
        } finally {
            exporting.remove()
        }
    }

    @Synchronized
    fun glsl(source: String, vertex: Boolean): String {
        val path = stagePath(source, vertex)
        val result = cache[path] ?: ShaderMaterials.compiledStage(path) ?: try {
            val backend = HollowAddonManager.findService(SlangBackend::class) ?: tooling
            checkNotNull(backend) { "Missing $path. Install HollowEngine SDK and re-export the material." }
                .glsl(source, vertex)
        } catch (e: LinkageError) {
            throw IllegalStateException("Cannot load Slang SDK: ${e.message}", e)
        }
        if (cache.size >= MEMORY_ENTRIES && path !in cache) cache.remove(cache.keys.first())
        cache[path] = result
        exporting.get()?.put("assets/hollowengine/$path", result)
        return result
    }

    @Synchronized
    fun clear() = cache.clear()
}
