package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.scripting.source.SandboxScriptSource
import java.io.File
import java.nio.file.Files
import java.util.jar.JarFile

/** Provides authored [ScenePrefab] files for a single namespace. */
interface PrefabSource {
    val namespace: String
    fun list(): List<ResourceLocation>
    fun read(id: ResourceLocation): ScenePrefab?
}

/** Reads `*.prefab` files recursively from a directory on disk. */
open class DirectoryPrefabSource(
    override val namespace: String,
    val directory: File,
) : PrefabSource {
    override fun list(): List<ResourceLocation> {
        if (!directory.isDirectory) return emptyList()
        return directory.walkTopDown()
            .onEnter { !Files.isSymbolicLink(it.toPath()) }
            .filter { it.isFile && it.name.endsWith(ScenePrefab.EXTENSION, ignoreCase = true) }
            .mapNotNull { file ->
                val relative = file.relativeTo(directory).invariantSeparatorsPath
                val path = relative.dropLast(ScenePrefab.EXTENSION.length)
                ResourceLocation.tryBuild(namespace, path)
            }
            .sortedBy(ResourceLocation::getPath)
            .toList()
    }

    override fun read(id: ResourceLocation): ScenePrefab? {
        if (id.namespace != namespace) return null
        val file = resolveFile(id.path) ?: return null
        if (!file.isFile) return null
        return if (file.length() == 0L) ScenePrefab.empty() else file.inputStream().use(ScenePrefab::read)
    }

    private fun resolveFile(path: String): File? {
        val base = directory.toPath().toAbsolutePath().normalize()
        val resolved = base.resolve("$path${ScenePrefab.EXTENSION}").normalize()
        if (!resolved.startsWith(base) || resolved == base) return null
        return resolved.toFile()
    }
}

/** The sandbox project's `hollowengine/prefabs` directory, published under the project's namespace. */
class SandboxPrefabSource(
    root: File = DirectoryManager.HOLLOW_ENGINE.toFile(),
    namespace: String = SandboxScriptSource.readDescriptor(root.resolve(SandboxScriptSource.DESCRIPTOR_PATH)).id,
) : DirectoryPrefabSource(namespace, root.resolve(ScenePrefabs.DIRECTORY)) {
    init {
        directory.mkdirs()
    }
}

/** Prefabs shipped inside an addon jar under `prefabs/`. */
class AddonPrefabSource(
    override val namespace: String,
    private val archive: File,
) : PrefabSource {
    private val entries: Map<String, String> = readEntries()

    override fun list(): List<ResourceLocation> = entries.keys.sorted().mapNotNull { path ->
        ResourceLocation.tryBuild(namespace, path)
    }

    override fun read(id: ResourceLocation): ScenePrefab? {
        if (id.namespace != namespace) return null
        val entryName = entries[id.path] ?: return null
        return JarFile(archive).use { jar ->
            val entry = jar.getJarEntry(entryName) ?: return@use null
            if (entry.size == 0L) ScenePrefab.empty() else jar.getInputStream(entry).use(ScenePrefab::read)
        }
    }

    private fun readEntries(): Map<String, String> = JarFile(archive).use { jar ->
        val collected = LinkedHashMap<String, String>()
        jar.entries().asSequence().filterNot { it.isDirectory }.forEach { entry ->
            val name = entry.name
            if (!name.startsWith(ScenePrefabs.PREFIX) || !name.endsWith(ScenePrefab.EXTENSION, ignoreCase = true)) {
                return@forEach
            }
            val path = name.removePrefix(ScenePrefabs.PREFIX).dropLast(ScenePrefab.EXTENSION.length)
            if (ResourceLocation.tryBuild(namespace, path) != null) collected[path] = name
        }
        collected
    }
}

/**
 * Resolves [ScenePrefab] assets by [ResourceLocation] across the sandbox project (`hollowengine/prefabs/`)
 * and loaded addons (`prefabs/` inside each addon jar), supporting nested subdirectories.
 */
object ScenePrefabs {
    const val DIRECTORY = "prefabs"
    const val PREFIX = "$DIRECTORY/"

    private val lock = Any()
    private val sources = LinkedHashMap<String, PrefabSource>()

    @Volatile
    private var sandboxSource: SandboxPrefabSource = SandboxPrefabSource()

    init {
        sources[sandboxSource.namespace] = sandboxSource
    }

    val sandbox: SandboxPrefabSource get() = sandboxSource

    val sandboxNamespace: String get() = sandboxSource.namespace

    fun isPrefabDirectory(path: String): Boolean = path == DIRECTORY || path.startsWith(PREFIX)

    fun sources(): List<PrefabSource> = synchronized(lock) { sources.values.toList() }

    fun source(namespace: String): PrefabSource? = synchronized(lock) { sources[namespace] }

    fun register(source: PrefabSource) {
        synchronized(lock) {
            val existing = sources[source.namespace]
            require(existing == null) {
                "Prefab namespace '${source.namespace}' is already provided by $existing"
            }
            sources[source.namespace] = source
        }
    }

    fun unregister(namespace: String) {
        synchronized(lock) {
            if (namespace != sandboxSource.namespace) sources.remove(namespace)
        }
    }

    fun reloadSandbox(source: SandboxPrefabSource = SandboxPrefabSource()) {
        synchronized(lock) {
            val previous = sandboxSource
            if (sources[previous.namespace] === previous) sources.remove(previous.namespace)
            sandboxSource = source
            sources[source.namespace] = source
        }
    }

    /**
     * Parses a prefab reference into a [ResourceLocation].
     * Qualified references (`ns:dir/name`) target namespace `ns`; unqualified references target [sandboxNamespace].
     */
    fun parse(raw: String): ResourceLocation? {
        val trimmed = raw.trim().replace('\\', '/').trimStart('/')
        if (trimmed.isEmpty()) return null
        val withoutExtension = if (trimmed.endsWith(ScenePrefab.EXTENSION, ignoreCase = true)) {
            trimmed.dropLast(ScenePrefab.EXTENSION.length)
        } else {
            trimmed
        }
        val colon = withoutExtension.indexOf(':')
        if (colon >= 0) {
            val namespace = withoutExtension.substring(0, colon)
            val path = withoutExtension.substring(colon + 1).removePrefix(PREFIX)
            return ResourceLocation.tryBuild(namespace, path)
        }
        return ResourceLocation.tryBuild(sandboxNamespace, withoutExtension.removePrefix(PREFIX))
    }

    /** Converts a sandbox project path such as `prefabs/npcs/guard.prefab` into its [ResourceLocation]. */
    fun resourceLocationOf(projectPath: String): ResourceLocation? {
        val normalized = projectPath.replace('\\', '/').trimStart('/')
        if (!normalized.startsWith(PREFIX) || !normalized.endsWith(ScenePrefab.EXTENSION, ignoreCase = true)) return null
        val path = normalized.removePrefix(PREFIX).dropLast(ScenePrefab.EXTENSION.length)
        return ResourceLocation.tryBuild(sandboxNamespace, path)
    }

    fun list(namespace: String? = null): List<ResourceLocation> {
        val targets = if (namespace == null) sources() else listOfNotNull(source(namespace))
        return targets.flatMap { source ->
            runCatching { source.list() }
                .onFailure { HollowEngine.LOGGER.error("Failed to list prefabs of '{}'", source.namespace, it) }
                .getOrDefault(emptyList())
        }
    }

    fun get(id: ResourceLocation): ScenePrefab? = source(id.namespace)?.let { source ->
        runCatching { source.read(id) }
            .onFailure { HollowEngine.LOGGER.error("Failed to read prefab '{}'", id, it) }
            .getOrNull()
    }

    fun get(raw: String): ScenePrefab? = parse(raw)?.let(::get)
}
