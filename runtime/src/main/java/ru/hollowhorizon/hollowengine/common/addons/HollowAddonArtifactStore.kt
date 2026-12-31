package ru.hollowhorizon.hollowengine.common.addons

import ru.hollowhorizon.hollowengine.bootstrap.runtime.AddonBootstrapContract
import ru.hollowhorizon.hollowengine.bootstrap.runtime.RuntimePlatform
import ru.hollowhorizon.hollowengine.common.files.CacheCleanup
import ru.hollowhorizon.hollowengine.common.scripting.MIXIN_SCRIPT_EXTENSION
import ru.hollowhorizon.hollowengine.common.scripting.STARTUP_SCRIPT_EXTENSION
import ru.hollowhorizon.hollowengine.common.scripting.cache.ScriptFingerprint
import ru.hollowhorizon.hollowengine.common.scripting.source.AddonScriptSource
import ru.hollowhorizon.hollowengine.runtime.remap.PayloadRemapTable
import ru.hollowhorizon.hollowengine.runtime.remap.applyTo
import java.io.File
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.jar.JarInputStream
import java.util.jar.JarOutputStream
import java.util.zip.Deflater

internal data class HollowAddonCandidate(
    val sourceFile: File,
    val sourceLength: Long,
    val sourceModifiedAt: Long,
    val artifactFile: File,
    val classesFile: File,
    val compilationClassesFile: File?,
    val fingerprint: String,
    val descriptor: HollowAddonDescriptor,
    val requiresBootstrapLibraries: Boolean,
    val hasStartupScripts: Boolean,
    val hasMixinScripts: Boolean,
    val hasAssets: Boolean,
    val hasData: Boolean,
    val embeddedModId: String? = null,
) {
    /** Identifies the installed file whatever it holds at the moment; [sourceFile] is canonical. */
    val key: String get() = sourceFile.path

    fun isSameArtifact(other: HollowAddonCandidate): Boolean = key == other.key && fingerprint == other.fingerprint
}

internal class HollowAddonArtifactStore(
    private val cacheRoot: File,
    private val platform: RuntimePlatform = HollowAddonRuntimeEnvironment.platform,
    private val runtimeNamespace: HollowAddonMappingNamespace = HollowAddonRuntimeEnvironment.mappingNamespace(),
    private val runtimeIdentity: () -> String = { ScriptFingerprint.currentRuntimeIdentity },
) {
    private val hostLibraries = listOf(
        "kotlin-stdlib",
        "kotlin-reflect",
        "kotlinx-coroutines",
        "koin-core",
        "slf4j-",
        "log4j-",
        "annotations-",
    ) + AddonBootstrapContract.HOST_NATIVE_LIBRARY_PREFIXES

    /**
     * Drops everything staged for jars other than those with [fingerprints]. Copies, unpacked classes and
     * libraries of addon versions that were replaced or removed.
     */
    fun retain(fingerprints: Set<String>) {
        listOf("artifacts", "variants", "libraries").forEach { area ->
            CacheCleanup.retain(cacheRoot.resolve(area), fingerprints)
        }
    }

    fun stage(sourceFile: File): HollowAddonCandidate {
        require(sourceFile.isFile && sourceFile.extension.equals("jar", ignoreCase = true)) {
            "Addon artifact is not a jar: ${sourceFile.absolutePath}"
        }
        val sourceLength = sourceFile.length()
        val sourceModifiedAt = sourceFile.lastModified()
        val fingerprint = sourceFile.sha256()
        val stagingDirectory = cacheRoot.resolve("artifacts").resolve(fingerprint)
        val stagedFile = stagingDirectory.resolve("addon.jar")
        if (!stagedFile.isFile || stagedFile.length() != sourceFile.length()) {
            stagingDirectory.mkdirs()
            Files.copy(sourceFile.toPath(), stagedFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        val sourceChanged = sourceFile.length() != sourceLength || sourceFile.lastModified() != sourceModifiedAt
        val stagedFingerprint = stagedFile.sha256()
        if (sourceChanged || stagedFingerprint != fingerprint) {
            Files.deleteIfExists(stagedFile.toPath())
            throw IllegalStateException("Addon jar changed while it was being staged: ${sourceFile.name}")
        }
        val descriptor = HollowAddonDescriptorReader.read(stagedFile, platform = platform)
        require(descriptor.hostModId == null) {
            "A mod-bound addon must use ${HollowAddonLayout.EMBEDDED_MOD_DESCRIPTOR}: ${sourceFile.name}"
        }
        val contents = JarFile(stagedFile).use { jar ->
            HollowAddonLayout.requireCurrentFormat(jar)
            val names = jar.entries().asSequence().filterNot { it.isDirectory }.map { it.name }.toList()
            Contents(
                requiresBootstrapLibraries = names.any { name ->
                    name.startsWith(AddonBootstrapContract.BOOTSTRAP_LIBRARY_PATH) && name.endsWith(".jar")
                },
                hasStartupScripts = names.any { isScript(it, STARTUP_SCRIPT_EXTENSION) },
                hasMixinScripts = names.any { isScript(it, MIXIN_SCRIPT_EXTENSION) },
                hasAssets = names.any { it.startsWith(HollowAddonLayout.ASSETS_PREFIX) },
                hasData = names.any { it.startsWith(HollowAddonLayout.DATA_PREFIX) },
            )
        }
        val classes = unpackClasses(stagedFile, fingerprint)
        return HollowAddonCandidate(
            sourceFile = sourceFile.canonicalFile,
            sourceLength = sourceLength,
            sourceModifiedAt = sourceModifiedAt,
            artifactFile = stagedFile,
            classesFile = classes.runtime,
            compilationClassesFile = classes.named,
            fingerprint = fingerprint,
            descriptor = descriptor.copy(mappingNamespace = runtimeNamespace),
            requiresBootstrapLibraries = contents.requiresBootstrapLibraries,
            hasStartupScripts = contents.hasStartupScripts,
            hasMixinScripts = contents.hasMixinScripts,
            hasAssets = contents.hasAssets,
            hasData = contents.hasData,
        )
    }

    /** A mod-bound addon uses the classes and classloader already installed by the mod loader. */
    fun stageEmbedded(sourceFile: File, modId: String): HollowAddonCandidate {
        require(sourceFile.isFile && sourceFile.extension.equals("jar", ignoreCase = true)) {
            "Installed mod is not a jar: ${sourceFile.absolutePath}"
        }
        val descriptor = HollowAddonDescriptorReader.read(sourceFile, HollowAddonLayout.EMBEDDED_MOD_DESCRIPTOR, platform)
        require(descriptor.hostModId == modId) {
            "Embedded addon '${descriptor.id}' belongs to '${descriptor.hostModId}', not '$modId'"
        }
        val entrypoint = requireNotNull(descriptor.entrypoint) { "Embedded addon '${descriptor.id}' has no entrypoint" }
        val hasAssets = JarFile(sourceFile, false).use { jar ->
            require(jar.getJarEntry(entrypoint.replace('.', '/') + ".class") != null) {
                "Entrypoint $entrypoint is absent from the installed mod jar ${sourceFile.name}"
            }
            jar.entries().asSequence().any { !it.isDirectory && it.name.startsWith(HollowAddonLayout.ASSETS_PREFIX) }
        }
        val file = sourceFile.canonicalFile
        return HollowAddonCandidate(
            sourceFile = file,
            sourceLength = file.length(),
            sourceModifiedAt = file.lastModified(),
            artifactFile = file,
            classesFile = file,
            compilationClassesFile = null,
            fingerprint = file.sha256(),
            descriptor = descriptor.copy(
                modRequirements = descriptor.modRequirements.filterNot { it.id == modId } + HollowAddonDependency(modId),
            ),
            requiresBootstrapLibraries = false,
            hasStartupScripts = false,
            hasMixinScripts = false,
            hasAssets = hasAssets,
            hasData = false,
            embeddedModId = modId,
        )
    }

    private class Contents(
        val requiresBootstrapLibraries: Boolean,
        val hasStartupScripts: Boolean,
        val hasMixinScripts: Boolean,
        val hasAssets: Boolean,
        val hasData: Boolean,
    )

    private class StagedClasses(val runtime: File, val named: File)

    private fun unpackClasses(artifact: File, fingerprint: String): StagedClasses {
        val variantCacheKey = "${platform.id()}-${runtimeNamespace.id}"
        val outputDirectory = cacheRoot.resolve("variants").resolve(fingerprint).resolve(variantCacheKey)
        val runtime = outputDirectory.resolve("classes.jar")
        return JarFile(artifact).use { jar ->
            val remapEntry = if (runtimeNamespace == HollowAddonMappingNamespace.INTERMEDIARY)
                jar.getJarEntry(HollowAddonLayout.REMAP_TABLE) else null
            val named = if (remapEntry != null) outputDirectory.resolve("named.jar") else runtime
            if (!named.isFile) {
                materialize(named) { output -> unpackNamed(jar, output) }
            }
            if (remapEntry != null && !runtime.isFile) {
                val table = jar.getInputStream(remapEntry).use(PayloadRemapTable::read)
                materialize(runtime) { output -> table.applyTo(named, output, artifactRuntime = runtimeIdentity()) }
            }
            StagedClasses(runtime, named)
        }
    }

    private fun materialize(file: File, write: (File) -> Unit) {
        val directory = Files.createDirectories(file.parentFile.toPath())
        val temporary = Files.createTempFile(directory, file.name, ".tmp")
        try {
            write(temporary.toFile())
            try {
                Files.move(temporary, file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun unpackNamed(jar: JarFile, output: File) {
        val classes = listOfNotNull(
            jar.getJarEntry(HollowAddonLayout.platformClassesJar(platform)),
            jar.getJarEntry(HollowAddonLayout.CLASSES_JAR),
        )
        val scripts = jar.entries().asSequence().filterNot { it.isDirectory }.filter { entry ->
            entry.name.startsWith(HollowAddonLayout.SOURCE_PREFIX) || entry.name.startsWith(HollowAddonLayout.COMPILED_PREFIX)
        }.toList()
        if (classes.size == 1 && scripts.isEmpty()) {
            jar.getInputStream(classes.single())
                .use { Files.copy(it, output.toPath(), StandardCopyOption.REPLACE_EXISTING) }
        } else {
            writeUnpacked(jar, classes, scripts, output)
        }
    }

    private fun writeUnpacked(jar: JarFile, classes: List<JarEntry>, scripts: List<JarEntry>, target: File) {
        JarOutputStream(target.outputStream().buffered()).use { output ->
            output.setLevel(Deflater.BEST_SPEED)
            val written = HashSet<String>()
            fun put(name: String, input: InputStream) {
                if (!written.add(name)) return
                output.putNextEntry(JarEntry(name))
                input.copyTo(output)
                output.closeEntry()
            }

            classes.forEach { entry ->
                JarInputStream(jar.getInputStream(entry)).use { nested ->
                    generateSequence { nested.nextJarEntry }.filterNot { it.isDirectory }
                        .forEach { put(it.name, nested) }
                }
            }
            scripts.forEach { entry -> jar.getInputStream(entry).use { put(entry.name, it) } }
        }
    }

    private fun isScript(name: String, extension: String): Boolean {
        val source = ".$extension"
        val compiled = source + AddonScriptSource.COMPILED_SUFFIX
        return name.startsWith(AddonScriptSource.SOURCE_PREFIX) && name.endsWith(source) || name.startsWith(
            AddonScriptSource.COMPILED_PREFIX
        ) && name.endsWith(compiled)
    }

    fun extractLibraries(candidate: HollowAddonCandidate): List<File> {
        val libraryDirectory = cacheRoot.resolve("libraries").resolve(candidate.fingerprint)
        libraryDirectory.mkdirs()
        return JarFile(candidate.artifactFile).use { jar ->
            jar.entries().asSequence()
                .filter { !it.isDirectory && it.name.startsWith(LIBRARY_PATH) && it.name.endsWith(".jar") }
                .mapNotNull { entry ->
                    val fileName = entry.name.substringAfterLast('/')
                    if (hostLibraries.any(fileName::startsWith)) return@mapNotNull null
                    val outputFile = libraryDirectory.resolve(fileName).canonicalFile
                    require(outputFile.parentFile == libraryDirectory.canonicalFile) {
                        "Illegal bundled library path '${entry.name}'"
                    }
                    if (!outputFile.isFile || outputFile.length() != entry.size) {
                        jar.getInputStream(entry).use { input ->
                            Files.copy(input, outputFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                        }
                    }
                    outputFile
                }.toList()
        }
    }

    private fun File.sha256(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        inputStream().buffered().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
    }

    private companion object {
        const val LIBRARY_PATH = AddonBootstrapContract.REGULAR_LIBRARY_PATH
    }
}
