package ru.hollowhorizon.hollowengine.client.shadergraph

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.ptr.LongByReference
import java.nio.file.Files

/** The C request API from slang-deprecated.h. All supported Minecraft platforms have 64-bit size_t. */
private interface SlangApi : Library {
    fun spCreateSession(reserved: Pointer?): Pointer?
    fun spCreateCompileRequest(session: Pointer): Pointer?
    fun spDestroyCompileRequest(request: Pointer)
    fun spSetCodeGenTarget(request: Pointer, target: Int)
    fun spSetLineDirectiveMode(request: Pointer, mode: Int)
    fun spAddTranslationUnit(request: Pointer, language: Int, name: String): Int
    fun spAddTranslationUnitSourceString(request: Pointer, unit: Int, path: String, source: String)
    fun spAddEntryPoint(request: Pointer, unit: Int, name: String, stage: Int): Int
    fun spCompile(request: Pointer): Int
    fun spGetDiagnosticOutput(request: Pointer): String?
    fun spGetEntryPointCode(request: Pointer, entry: Int, size: LongByReference): Pointer?
}

/** One global session (including the standard library) for the lifetime of the client. */
internal object SlangCompiler {
    private const val GLSL = 2
    private const val SLANG = 1
    private const val NO_LINE_DIRECTIVES = 1
    private const val VERTEX = 1
    private const val FRAGMENT = 5

    private val api by lazy {
        val (os, file) = when {
            Platform.isWindows() -> "windows" to "slang-compiler.dll"
            Platform.isLinux() -> "linux" to "libslang-compiler.so.0.2026.22.1"
            Platform.isMac() -> "macos" to "libslang-compiler.0.2026.22.1.dylib"
            else -> error("Unsupported Slang platform: ${Platform.RESOURCE_PREFIX}")
        }
        val arch = when (Platform.ARCH) {
            "x86-64" -> "x86_64"
            "aarch64" -> "aarch64"
            else -> error("Unsupported Slang architecture: ${Platform.ARCH}")
        }
        val path = "/META-INF/natives/$os/$arch/lib/$file"
        val stream = checkNotNull(javaClass.getResourceAsStream(path)) { "Missing bundled Slang compiler: $path" }
        val library = stream.use {
            val directory = Files.createTempDirectory("hollowengine-slang-")
            directory.toFile().deleteOnExit()
            directory.resolve(file).also { target ->
                target.toFile().deleteOnExit()
                Files.copy(it, target)
            }
        }
        Native.load(library.toString(), SlangApi::class.java, mapOf(Library.OPTION_STRING_ENCODING to "UTF-8"))
    }

    private val session by lazy { checkNotNull(api.spCreateSession(null)) { "Cannot initialize Slang" } }
    private data class Key(val vertex: Boolean, val source: String)
    private val cache = LinkedHashMap<Key, String>(32, 0.75f, true)

    /** Templates share stages. Moving a node, editing preview values or changing mesh costs no native call. */
    @Synchronized
    fun glsl(source: String, vertex: Boolean): String {
        val key = Key(vertex, source)
        cache[key]?.let { return it }
        val result = try {
            compile(source, vertex)
        } catch (e: LinkageError) {
            throw IllegalStateException("Cannot load bundled Slang compiler: ${e.message}", e)
        }
        if (cache.size >= 64) cache.remove(cache.keys.first())
        cache[key] = result
        return result
    }

    private fun compile(source: String, vertex: Boolean): String {
        val request = checkNotNull(api.spCreateCompileRequest(session))
        try {
            api.spSetCodeGenTarget(request, GLSL)
            api.spSetLineDirectiveMode(request, NO_LINE_DIRECTIVES)
            val unit = api.spAddTranslationUnit(request, SLANG, "graph")
            api.spAddTranslationUnitSourceString(request, unit, "graph.slang", source)
            val entry = api.spAddEntryPoint(request, unit, "main", if (vertex) VERTEX else FRAGMENT)
            check(api.spCompile(request) >= 0) { api.spGetDiagnosticOutput(request) ?: "Slang compilation failed" }
            val size = LongByReference()
            val output = checkNotNull(api.spGetEntryPointCode(request, entry, size))
            return output.getByteArray(0, Math.toIntExact(size.value)).decodeToString().trimEnd('\u0000')
        } finally {
            api.spDestroyCompileRequest(request)
        }
    }
}
