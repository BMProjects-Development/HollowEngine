package ru.hollowhorizon.hollowengine.client.shadergraph

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.ptr.LongByReference
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat

/** The C request API from slang-deprecated.h. All supported Minecraft platforms have 64-bit size_t. */
private interface SlangApi : Library {
    fun spCreateSession(reserved: Pointer?): Pointer?
    fun spDestroySession(session: Pointer)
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

/** One session (including the standard library) per loaded SDK. */
class NativeSlangCompiler : SlangBackend, AutoCloseable {
    private companion object {
        private const val GLSL = 2
        private const val SLANG = 1
        private const val NO_LINE_DIRECTIVES = 1
        private const val VERTEX = 1
        private const val FRAGMENT = 5
    }

    private val api by lazy {
        val (os, file) = when {
            Platform.isWindows() -> "windows" to "slang-compiler.dll"
            Platform.isLinux() -> "linux" to "libslang-compiler.so"
            Platform.isMac() -> "macos" to "libslang-compiler.dylib"
            else -> error("Unsupported Slang platform: ${Platform.RESOURCE_PREFIX}")
        }
        val arch = when (Platform.ARCH) {
            "x86-64" -> "x86_64"
            "aarch64" -> "aarch64"
            else -> error("Unsupported Slang architecture: ${Platform.ARCH}")
        }
        val path = "/META-INF/natives/$os/$arch/lib/slang-compiler"
        val bytes = checkNotNull(javaClass.getResourceAsStream(path)) { "Missing SDK library: $path" }.use { it.readBytes() }
        fun digest(data: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data))
        val version = digest(bytes)
        val cache = System.getProperty("hollowengine.slang.cache")?.let { Path.of(it) }
            ?: DirectoryManager.HOLLOW_ENGINE.resolve(".cache/natives")
        val directory = Files.createDirectories(cache.resolve(version))
        val library = directory.resolve(file)
        if (!Files.isRegularFile(library) || digest(Files.readAllBytes(library)) != version) {
            val temp = Files.createTempFile(directory, "slang", ".tmp")
            try {
                Files.write(temp, bytes)
                Files.move(temp, library, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(temp)
            }
        }
        Native.load(library.toString(), SlangApi::class.java, mapOf(Library.OPTION_STRING_ENCODING to "UTF-8"))
    }

    private var session: Pointer? = null
    private var closed = false

    @Synchronized
    override fun close() {
        closed = true
        session?.let { api.spDestroySession(it) }
        session = null
    }

    // Slang requests share a mutable native session.
    @Synchronized
    override fun glsl(source: String, vertex: Boolean): String {
        check(!closed) { "Slang SDK has been unloaded" }
        val current = session ?: checkNotNull(api.spCreateSession(null)) { "Cannot initialize Slang" }.also { session = it }
        val request = checkNotNull(api.spCreateCompileRequest(current))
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
