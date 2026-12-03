package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.ResourceManager
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.models.ModelResourceIO
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxFormat
import ru.hollowhorizon.hollowengine.common.scripting.source.SandboxScriptSource
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.jar.JarFile

/** Provides authored [ScenePrefab] files for a single namespace. */
interface PrefabSource {
    val namespace: String
    fun list(): List<ResourceLocation>
    fun read(id: ResourceLocation): ScenePrefab?

    /** Reads a raw companion sub-file inside `<prefab>.hemeta/` relative to the prefabs root, if present. */
    fun readCompanion(relativePath: String): ByteArray? = null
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

    override fun readCompanion(relativePath: String): ByteArray? {
        val clean = relativePath.replace('\\', '/').trimStart('/')
        if (clean.isEmpty()) return null
        val base = directory.toPath().toAbsolutePath().normalize()
        val resolved = base.resolve(clean).normalize()
        if (!resolved.startsWith(base) || resolved == base) return null
        val file = resolved.toFile()
        return if (file.isFile) file.readBytes() else null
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

/** Prefabs and effects shipped inside an addon jar. */
class AddonPrefabSource(
    override val namespace: String,
    private val archive: File,
) : PrefabSource {
    private val entries: Map<String, String> = readEntries()

    override fun list(): List<ResourceLocation> = entries.keys.asSequence()
        .filterNot { it.endsWith(VfxFormat.EXTENSION, ignoreCase = true) }
        .sorted()
        .mapNotNull { path -> ResourceLocation.tryBuild(namespace, path) }
        .toList()

    override fun read(id: ResourceLocation): ScenePrefab? {
        if (id.namespace != namespace) return null
        val entryName = entries[id.path] ?: return null
        return JarFile(archive).use { jar ->
            val entry = jar.getJarEntry(entryName) ?: return@use null
            when {
                entryName.endsWith(VfxFormat.EXTENSION) -> jar.getInputStream(entry).use { VfxBranch.read(it.readBytes()) }
                entry.size == 0L -> ScenePrefab.empty()
                else -> jar.getInputStream(entry).use(ScenePrefab::read)
            }
        }
    }

    override fun readCompanion(relativePath: String): ByteArray? {
        val clean = relativePath.replace('\\', '/').trimStart('/')
        if (clean.isEmpty()) return null
        val candidates = listOf(
            "${ScenePrefabs.PREFIX}$clean",
            "data/$namespace/${ScenePrefabs.PREFIX}$clean",
            "assets/$namespace/${ScenePrefabs.PREFIX}$clean",
        )
        return JarFile(archive).use { jar ->
            for (candidate in candidates) {
                val entry = jar.getJarEntry(candidate) ?: continue
                if (!entry.isDirectory) return@use jar.getInputStream(entry).use { it.readBytes() }
            }
            null
        }
    }

    private fun readEntries(): Map<String, String> = JarFile(archive).use { jar ->
        val prioritized = LinkedHashMap<String, Pair<Int, String>>()
        val prefixes = listOf(
            ScenePrefabs.PREFIX to 0,
            "data/$namespace/${ScenePrefabs.PREFIX}" to 1,
            "assets/$namespace/${ScenePrefabs.PREFIX}" to 2,
        )
        val assetPrefix = "assets/$namespace/"
        val dataPrefix = "data/$namespace/"
        jar.entries().asSequence().filterNot { it.isDirectory }.forEach { entry ->
            val name = entry.name
            if (name.endsWith(VfxFormat.EXTENSION)) {
                val (prefix, priority) = when {
                    name.startsWith(assetPrefix) -> assetPrefix to -2
                    name.startsWith(dataPrefix) -> dataPrefix to -1
                    else -> return@forEach
                }
                val path = name.removePrefix(prefix)
                if (ResourceLocation.tryBuild(namespace, path) != null &&
                    priority < (prioritized[path]?.first ?: Int.MAX_VALUE)
                ) prioritized[path] = priority to name
                return@forEach
            }
            if (!name.endsWith(ScenePrefab.EXTENSION, ignoreCase = true)) return@forEach
            val match = prefixes.firstOrNull { (prefix, _) -> name.startsWith(prefix) } ?: return@forEach
            val path = name.removePrefix(match.first).dropLast(ScenePrefab.EXTENSION.length)
            if (path.isEmpty() || ResourceLocation.tryBuild(namespace, path) == null) return@forEach
            val existing = prioritized[path]
            if (existing == null || match.second < existing.first) {
                prioritized[path] = match.second to name
            }
        }
        prioritized.mapValues { it.value.second }
    }
}

/**
 * Resolves [ScenePrefab] assets by [ResourceLocation] across the sandbox project (`hollowengine/prefabs/`),
 * loaded addons (`prefabs/` inside each addon jar), and imported 3D model files via [ModelPrefabImporter].
 */
object ScenePrefabs {
    const val DIRECTORY = "prefabs"
    const val PREFIX = "$DIRECTORY/"

    private val lock = Any()
    private val sources = LinkedHashMap<String, PrefabSource>()
    private var serverResourcePrefabs = LinkedHashMap<ResourceLocation, ScenePrefab>()
    private var clientResourcePrefabs = LinkedHashMap<ResourceLocation, ScenePrefab>()
    private var serverResourceEffects = LinkedHashMap<ResourceLocation, ScenePrefab>()
    private var clientResourceEffects = LinkedHashMap<ResourceLocation, ScenePrefab>()

    private fun resourcePrefabs(side: LogicalSide) =
        if (side == LogicalSide.CLIENT) clientResourcePrefabs else serverResourcePrefabs

    private fun resourceEffects(side: LogicalSide) =
        if (side == LogicalSide.CLIENT) clientResourceEffects else serverResourceEffects

    private var syncedServerCatalog: Set<ResourceLocation> = emptySet()
    private val catalogListeners = CopyOnWriteArrayList<() -> Unit>()
    private val effectReloadListeners = CopyOnWriteArrayList<(LogicalSide, ResourceLocation) -> Unit>()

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

    fun onCatalogChanged(listener: () -> Unit) {
        catalogListeners += listener
    }

    internal fun notifyCatalogChanged() {
        catalogListeners.forEach { it() }
    }

    internal fun onEffectReloaded(listener: (LogicalSide, ResourceLocation) -> Unit) {
        effectReloadListeners += listener
    }

    fun register(source: PrefabSource) {
        synchronized(lock) {
            val existing = sources[source.namespace]
            require(existing == null) {
                "Prefab namespace '${source.namespace}' is already provided by $existing"
            }
            sources[source.namespace] = source
        }
        notifyCatalogChanged()
    }

    fun unregister(namespace: String) {
        val removed = synchronized(lock) {
            if (namespace != sandboxSource.namespace) sources.remove(namespace) != null else false
        }
        if (removed) notifyCatalogChanged()
    }

    fun reloadSandbox(source: SandboxPrefabSource = SandboxPrefabSource()) {
        synchronized(lock) {
            val previous = sandboxSource
            if (sources[previous.namespace] === previous) sources.remove(previous.namespace)
            sandboxSource = source
            sources[source.namespace] = source
        }
        notifyCatalogChanged()
    }

    fun reloadResourcePrefabs(side: LogicalSide, manager: ResourceManager) {
        val loaded = LinkedHashMap<ResourceLocation, ScenePrefab>()
        val resources = runCatching {
            manager.listResources(DIRECTORY) { it.path.endsWith(ScenePrefab.EXTENSION, ignoreCase = true) }
        }.onFailure { error ->
            HollowEngine.LOGGER.error("Failed to list {} prefabs from resource manager", side, error)
        }.getOrDefault(emptyMap())

        for ((location, resource) in resources) {
            if (!location.path.startsWith(PREFIX) || !location.path.endsWith(ScenePrefab.EXTENSION, ignoreCase = true)) {
                continue
            }
            val prefabPath = location.path.removePrefix(PREFIX).dropLast(ScenePrefab.EXTENSION.length)
            if (prefabPath.isEmpty()) continue
            val id = ResourceLocation.tryBuild(location.namespace, prefabPath) ?: continue
            runCatching {
                val bytes = resource.open().use { it.readBytes() }
                if (bytes.isEmpty()) ScenePrefab.empty() else ScenePrefab.read(bytes.inputStream())
            }.onSuccess { prefab ->
                loaded[id] = prefab
            }.onFailure { error ->
                HollowEngine.LOGGER.warn("Skipping malformed prefab resource '{}': {}", location, error.message)
            }
        }

        val loadedEffects = LinkedHashMap<ResourceLocation, ScenePrefab>()
        val effectResources = runCatching {
            manager.listResources(VfxFormat.RESOURCE_FOLDER) { it.path.endsWith(VfxFormat.EXTENSION) }
        }.onFailure { error ->
            HollowEngine.LOGGER.error("Failed to list {} effects from resource manager", side, error)
        }.getOrDefault(emptyMap())

        for ((id, resource) in effectResources) {
            runCatching { resource.open().use { VfxBranch.read(it.readBytes()) } }
                .onSuccess { loadedEffects[id] = it }
                .onFailure { HollowEngine.LOGGER.warn("Could not read effect {}", id, it) }
        }

        synchronized(lock) {
            when (side) {
                LogicalSide.SERVER -> {
                    serverResourcePrefabs = loaded
                    serverResourceEffects = loadedEffects
                }
                LogicalSide.CLIENT -> {
                    clientResourcePrefabs = loaded
                    clientResourceEffects = loadedEffects
                }
            }
        }
        notifyCatalogChanged()
    }

    internal fun clientEffects(): Set<ResourceLocation> = synchronized(lock) {
        LinkedHashSet(clientResourceEffects.keys)
    }

    /** Re-read the effective resource after a project save, on the thread owning this side. */
    internal fun reloadEffect(id: ResourceLocation, side: LogicalSide, manager: ResourceManager) {
        val updated = runCatching {
            ModelResourceIO.openLocal(id)?.use { VfxBranch.read(it.readBytes()) }
                ?: manager.getResource(id).orElse(null)?.open()?.use { VfxBranch.read(it.readBytes()) }
                ?: readEffect(id)
        }.getOrElse {
            HollowEngine.LOGGER.warn("Could not reload effect {}", id, it)
            return
        }
        synchronized(lock) {
            val entries = resourceEffects(side)
            if (updated == null) entries.remove(id) else entries[id] = updated
        }
        Scene.reloadDependentSources(side, id)
        effectReloadListeners.forEach { it(side, id) }
    }

    private fun readEffect(id: ResourceLocation): ScenePrefab? =
        if (ModelResourceIO.exists(id)) ModelResourceIO.open(id).use { VfxBranch.read(it.readBytes()) }
        else source(id.namespace)?.read(id)

    fun updateSyncedCatalog(ids: Collection<ResourceLocation>) {
        synchronized(lock) {
            syncedServerCatalog = ids.toCollection(LinkedHashSet())
        }
        notifyCatalogChanged()
    }

    fun clearSyncedCatalog() {
        val changed = synchronized(lock) {
            val wasNonEmpty = syncedServerCatalog.isNotEmpty()
            syncedServerCatalog = emptySet()
            wasNonEmpty
        }
        if (changed) notifyCatalogChanged()
    }

    internal fun clearResourcePrefabs() {
        synchronized(lock) {
            serverResourcePrefabs = LinkedHashMap()
            clientResourcePrefabs = LinkedHashMap()
            serverResourceEffects = LinkedHashMap()
            clientResourceEffects = LinkedHashMap()
            syncedServerCatalog = emptySet()
        }
        notifyCatalogChanged()
    }

    /**
     * Parses a prefab or model asset reference into a [ResourceLocation].
     * Model asset paths preserve their full path (`ns:models/hero.glb`); `.prefab` paths strip `prefabs/` and suffix.
     */
    fun parse(raw: String): ResourceLocation? {
        val trimmed = raw.trim().replace('\\', '/').trimStart('/')
        if (trimmed.isEmpty()) return null
        if (ModelPrefabImporter.isModelPath(trimmed) || trimmed.endsWith(VfxFormat.EXTENSION) && ':' in trimmed) {
            return ResourceLocation.tryParse(trimmed)
        }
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
        val snapshotSources: List<PrefabSource>
        val resourceIds = LinkedHashSet<ResourceLocation>()
        synchronized(lock) {
            snapshotSources = if (namespace == null) sources.values.toList() else listOfNotNull(sources[namespace])
            for (id in serverResourcePrefabs.keys) {
                if (namespace == null || id.namespace == namespace) resourceIds += id
            }
            for (id in clientResourcePrefabs.keys) {
                if (namespace == null || id.namespace == namespace) resourceIds += id
            }
            for (id in syncedServerCatalog) {
                if (namespace == null || id.namespace == namespace) resourceIds += id
            }
        }
        val collected = LinkedHashSet<ResourceLocation>()
        for (source in snapshotSources) {
            runCatching { source.list() }
                .onFailure { HollowEngine.LOGGER.error("Failed to list prefabs of '{}'", source.namespace, it) }
                .getOrDefault(emptyList())
                .forEach { collected += it }
        }
        collected += resourceIds
        return collected.asSequence()
            .filterNot { it.path.endsWith(VfxFormat.EXTENSION, ignoreCase = true) }
            .sortedWith(compareBy<ResourceLocation>({ it.namespace }, { it.path }))
            .toList()
    }

    fun get(id: ResourceLocation, side: LogicalSide = LogicalSide.SERVER): ScenePrefab? {
        if (id.path.endsWith(VfxFormat.EXTENSION)) {
            synchronized(lock) {
                resourceEffects(side)[id]?.let { return it }
            }
            val effect = runCatching { readEffect(id) }.onFailure {
                HollowEngine.LOGGER.warn("Could not read effect {}", id, it)
            }.getOrNull()
            return effect?.let { synchronized(lock) { resourceEffects(side).getOrPut(id) { effect } } }
        }
        if (ModelPrefabImporter.isModelAsset(id)) {
            return ModelPrefabImporter.getOrImport(id, side)
        }
        source(id.namespace)?.let { source ->
            val direct = runCatching { source.read(id) }
                .onFailure { HollowEngine.LOGGER.error("Failed to read prefab '{}'", id, it) }
                .getOrNull()
            if (direct != null) return direct
        }
        return synchronized(lock) {
            when (side) {
                LogicalSide.SERVER -> serverResourcePrefabs[id] ?: clientResourcePrefabs[id]
                LogicalSide.CLIENT -> clientResourcePrefabs[id] ?: serverResourcePrefabs[id]
            }
        }
    }

    fun get(raw: String, side: LogicalSide = LogicalSide.SERVER): ScenePrefab? = parse(raw)?.let { get(it, side) }

    /** Reads a raw companion file inside `<prefab>.hemeta/` from the matching [PrefabSource], if available. */
    fun readCompanion(id: ResourceLocation): ByteArray? {
        val relative = when {
            id.path.startsWith(PREFIX) -> id.path.removePrefix(PREFIX)
            else -> id.path
        }
        return source(id.namespace)?.readCompanion(relative)
    }

    internal fun evaluate(
        id: ResourceLocation,
        ancestorIds: Set<ResourceLocation> = emptySet(),
        side: LogicalSide = LogicalSide.SERVER,
    ): EvaluatedPrefab? {
        val prefab = get(id, side) ?: return null
        return PrefabEvaluator.evaluate(prefab, selfId = id.toString(), ancestorIds = ancestorIds, side = side)
    }

    internal fun evaluate(
        prefab: ScenePrefab,
        selfId: String = "<inline>",
        ancestorIds: Set<ResourceLocation> = emptySet(),
        side: LogicalSide = LogicalSide.SERVER,
    ): EvaluatedPrefab = PrefabEvaluator.evaluate(prefab, selfId = selfId, ancestorIds = ancestorIds, side = side)
}
