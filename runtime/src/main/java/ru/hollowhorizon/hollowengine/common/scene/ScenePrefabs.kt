package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.scripting.source.SandboxScriptSource
import ru.hollowhorizon.hollowengine.common.vfx.VfxFormat
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Resolves [ScenePrefab], `.vfx`, and imported 3D model assets by [ResourceLocation] through [EngineAssets].
 *
 * Prefabs may live anywhere under `assets/<namespace>/**/*.prefab` (for example `prefabs/`, `models/`, `ui/`)
 * and are addressed by their full [ResourceLocation] (`namespace:path/to/file.prefab`).
 */
object ScenePrefabs {
    const val DEFAULT_FOLDER = "prefabs"

    private val lock = Any()
    private val cache = PrefabCache()

    private var syncedServerCatalog: Set<ResourceLocation> = emptySet()
    private val catalogListeners = CopyOnWriteArrayList<() -> Unit>()
    private val effectReloadListeners = CopyOnWriteArrayList<(LogicalSide, ResourceLocation) -> Unit>()

    @Volatile
    private var cachedSandboxNamespace: String = readSandboxNamespace()

    val sandboxNamespace: String get() = cachedSandboxNamespace

    private fun readSandboxNamespace(): String =
        SandboxScriptSource.readDescriptor(EngineAssets.projectRoot.resolve(SandboxScriptSource.DESCRIPTOR_PATH).toFile()).id

    fun reloadSandbox() {
        cachedSandboxNamespace = readSandboxNamespace()
        cache.invalidate()
        notifyCatalogChanged()
    }

    internal fun invalidate(side: LogicalSide, id: ResourceLocation? = null) = cache.invalidate(side, id)

    internal fun invalidateAll() {
        cache.invalidate()
        notifyCatalogChanged()
    }

    fun onCatalogChanged(listener: () -> Unit) {
        catalogListeners += listener
    }

    internal fun notifyCatalogChanged() {
        catalogListeners.forEach { it() }
    }

    internal fun onEffectReloaded(listener: (LogicalSide, ResourceLocation) -> Unit) {
        effectReloadListeners += listener
    }

    internal fun clientEffects(): Set<ResourceLocation> =
        EngineAssets.list(LogicalSide.CLIENT) { isVfxLocation(it) }

    /** Re-reads an edited `.vfx` asset on [side] after a project save. */
    internal fun reloadEffect(id: ResourceLocation, side: LogicalSide) {
        cache.invalidate(side, id)
        Scene.reloadDependentSources(side, id)
        effectReloadListeners.forEach { it(side, id) }
    }

    /** Re-reads an edited `.prefab` asset on [side] after a project save. */
    internal fun reloadPrefab(id: ResourceLocation, side: LogicalSide) {
        cache.invalidate(side, id)
        Scene.reloadDependentSources(side, id)
        notifyCatalogChanged()
    }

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

    fun isPrefabLocation(location: ResourceLocation): Boolean =
        location.path.endsWith(ScenePrefab.EXTENSION, ignoreCase = true) &&
            !CompanionMeta.isInsideCompanionFolder(location.path)

    fun isVfxLocation(location: ResourceLocation): Boolean =
        location.path.endsWith(VfxFormat.EXTENSION, ignoreCase = true) &&
            !CompanionMeta.isInsideCompanionFolder(location.path)

    /**
     * Parses a prefab, effect, or model reference into a canonical [ResourceLocation].
     * Requires an explicit `namespace:path` form.
     */
    fun parse(raw: String): ResourceLocation? {
        val trimmed = raw.trim().replace('\\', '/').trimStart('/')
        if (trimmed.isEmpty() || ':' !in trimmed) return null
        return ResourceLocation.tryParse(trimmed)
    }

    /** Converts a project path such as `assets/mymod/prefabs/guard.prefab` into its [ResourceLocation]. */
    fun resourceLocationOf(projectPath: String): ResourceLocation? {
        val location = EngineAssets.locationOfProjectPath(projectPath) ?: return null
        return location.takeIf { isPrefabLocation(it) || isVfxLocation(it) }
    }

    fun list(namespace: String? = null, side: LogicalSide? = null): List<ResourceLocation> {
        val collected = LinkedHashSet<ResourceLocation>()
        if (side == null || side == LogicalSide.SERVER) {
            collected += EngineAssets.list(LogicalSide.SERVER, namespace = namespace, filter = ::isPrefabLocation)
        }
        if (side == null || side == LogicalSide.CLIENT) {
            collected += EngineAssets.list(LogicalSide.CLIENT, namespace = namespace, filter = ::isPrefabLocation)
            synchronized(lock) {
                for (id in syncedServerCatalog) {
                    if (namespace == null || id.namespace == namespace) collected += id
                }
            }
        }
        return collected.sortedWith(compareBy<ResourceLocation>({ it.namespace }, { it.path }))
    }

    fun get(id: ResourceLocation, side: LogicalSide = LogicalSide.SERVER): ScenePrefab? {
        if (ModelPrefabImporter.isModelAsset(id)) return ModelPrefabImporter.getOrImport(id, side)
        return cache.get(side, id) {
            runCatching {
                val stream = EngineAssets.open(id, side) ?: return@runCatching null
                stream.use { input ->
                    val bytes = input.readAllBytes()
                    if (bytes.isEmpty()) ScenePrefab.empty() else ScenePrefab.read(bytes)
                }
            }.onFailure { HollowEngine.LOGGER.error("Failed to load prefab '{}' on {}", id, side, it) }.getOrNull()
        }
    }

    fun get(raw: String, side: LogicalSide = LogicalSide.SERVER): ScenePrefab? = parse(raw)?.let { get(it, side) }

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
