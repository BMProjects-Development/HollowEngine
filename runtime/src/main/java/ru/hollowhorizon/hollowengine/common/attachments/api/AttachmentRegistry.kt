package ru.hollowhorizon.hollowengine.common.attachments.api

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.api.extensions.EntityExtension
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry.DATA_NBT
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry.ROOT_NBT
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry.cacheForTransfer
import ru.hollowhorizon.hollowengine.common.attachments.components.ai.AIComponentSystems
import ru.hollowhorizon.hollowengine.common.attachments.sync.EntityStateSync
import ru.hollowhorizon.hollowengine.common.data.NbtDataStore
import ru.hollowhorizon.hollowengine.common.data.Sync
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.ComponentRegistry
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldData
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScriptRuntime
import java.util.*

private data class LevelEntityState(
    val byUuid: MutableMap<UUID, HollowAttachments> = linkedMapOf(),
)

/** The pieces of a [HollowAttachments] that outlive the entity instance they were attached to. */
private class PendingTransfer(
    val data: NbtDataStore?,
    val modelScene: SceneTransfer?,
)

private data class SideTransferState(
    val pendingByEntityUuid: MutableMap<UUID, PendingTransfer> = linkedMapOf(),
    val transferringEntityUuids: MutableSet<UUID> = linkedSetOf(),
)

/**
 * The per-level registry of [HollowAttachments], and the entity save/load hooks that persist them.
 */
object AttachmentRegistry {
    /** The single root every kind of attached state is written under. */
    private const val ROOT_NBT = "HollowEngine"
    private const val VERSION_NBT = "version"
    private const val DATA_NBT = "data"

    /**
     * The sync policy of every synced data key, kept beside [DATA_NBT] rather than inside it so the
     * document itself stays exactly what the script wrote.
     */
    private const val DATA_SYNC_NBT = "dataSync"
    private const val MODEL_SCENE_NBT = "scene"

    /** Bump when the layout under [ROOT_NBT] changes. */
    private const val CURRENT_VERSION = 3

    private val levelStates = Collections.synchronizedMap(WeakHashMap<Level, LevelEntityState>())
    private val sideTransferState = Collections.synchronizedMap(linkedMapOf<Boolean, SideTransferState>())

    /**
     * Attachments of an entity that is not in a level. For example, an instance being read from NBT
     * before it is added, and the copies worldgen builds only to write a structure's entities into a
     * chunk and then forgets.
     */
    private var Entity.detachedState: HollowAttachments?
        get() = (this as EntityExtension).`hollowengine$detachedAttachments`() as HollowAttachments?
        set(value) = (this as EntityExtension).`hollowengine$setDetachedAttachments`(value)

    fun initLevel(level: Level) {
        levelState(level)
    }

    fun tick(level: Level) {
        val states = synchronized(levelStates) {
            levelStates[level]?.byUuid?.values?.toList().orEmpty()
        }
        states.forEach { state ->
            val entity = state.entity
            if (entity.level() != level) return@forEach
            if (level.isClientSide) {
                state.tickSceneSyncGuard()
                return@forEach
            }
            AIComponentSystems.tickEntity(entity, state.sceneOrNull)
            if (state.scenePending) EntityStateSync.markDirty(entity)
        }
    }

    fun close(level: Level) {
        val lastOfItsSide = synchronized(levelStates) {
            levelStates.remove(level)?.byUuid?.values?.forEach {
                it.scope.cancel()
                it.closeRuntime()
            }
            levelStates.keys.none { it.isClientSide == level.isClientSide }
        }

        if (lastOfItsSide) synchronized(sideTransferState) { sideTransferState.remove(level.isClientSide) }
    }

    /** The attachments of [entity], created on first use. */
    fun attachments(entity: Entity): HollowAttachments = state(entity)

    /** The attachments of [entity], or null when it has none. Creates nothing. */
    fun attachmentsOrNull(entity: Entity): HollowAttachments? {
        entity.detachedState?.let { return if (entity.isInLevel) promote(entity) else it }
        return stateOrNull(entity.level(), entity.uuid)
    }

    /** Live entities with a scene, including owners with no model. */
    fun entitiesWithScene(level: Level): List<Entity> {
        val states = synchronized(levelStates) {
            levelStates[level]?.byUuid?.values?.toList().orEmpty()
        }
        return states.mapNotNull { state ->
            val entity = state.entity
            if (entity.level() !== level || entity.isRemoved || state.sceneOrNull == null) null else entity
        }
    }

    /** Visits every entity in [level] that currently has an active root [SceneObject]. */
    fun forEachSceneRoot(level: Level, action: (Entity, SceneObject) -> Unit) =
        forEachScene(level) { entity, scene -> for (root in scene.children) action(entity, root) }

    fun forEachScene(level: Level, action: (Entity, Scene) -> Unit) {
        val states = synchronized(levelStates) {
            levelStates[level]?.byUuid?.values?.toList().orEmpty()
        }
        for (state in states) {
            val entity = state.entity
            if (entity.level() !== level || entity.isRemoved) continue
            val scene = state.sceneOrNull ?: continue
            action(entity, scene)
        }
    }

    /**
     * Points entity's attachments at the entity that just joined the level and wakes any deferred node scripts.
     */
    fun onEntityJoinedLevel(entity: Entity) {
        val owner = stateOrNull(entity.level(), entity.uuid)?.entity
        if (owner != null && owner !== entity && owner.isInLevel) return

        promote(entity)
    }

    internal fun isPromoted(entity: Entity): Boolean =
        stateOrNull(entity.level(), entity.uuid)?.entity === entity

    fun syncVersion(entity: Entity): Long = existingState(entity)?.syncVersion ?: 0L

    fun setSyncVersion(entity: Entity, version: Long) {
        state(entity).syncVersion = version
    }

    fun nextSyncVersion(entity: Entity): Long = state(entity).let { ++it.syncVersion }

    fun lastSyncedData(entity: Entity): CompoundTag =
        existingState(entity)?.lastSyncedData ?: CompoundTag()

    fun setLastSyncedData(entity: Entity, data: CompoundTag) {
        state(entity).lastSyncedData = data
    }

    fun lastSyncedOwnerData(entity: Entity): CompoundTag =
        existingState(entity)?.lastSyncedOwnerData ?: CompoundTag()

    fun setLastSyncedOwnerData(entity: Entity, data: CompoundTag) {
        state(entity).lastSyncedOwnerData = data
    }

    fun coroutineScope(entity: Entity): CoroutineScope = state(entity).scope

    /** The entity's data store, or null when it has never been written to. Creates nothing. */
    fun entityDataOrNull(entity: Entity): NbtDataStore? = resolveState(entity)?.dataOrNull

    /** The entity's data store, creating both it and the entity's attachments on first use. */
    fun entityData(entity: Entity): NbtDataStore = state(entity).data

    fun saveEntity(entity: Entity, tag: CompoundTag) {
        val state = existingState(entity) ?: return

        try {
            val root = CompoundTag()
            root.putInt(VERSION_NBT, CURRENT_VERSION)

            state.savedScene()?.let { root.put(MODEL_SCENE_NBT, it) }

            state.dataOrNull?.takeUnless { it.isEmpty() }?.let {
                root.put(DATA_NBT, it.save())
                writeSyncPolicies(root, it.syncPolicies())
            }

            if (root.allKeys.any { it != VERSION_NBT }) tag.put(ROOT_NBT, root) else tag.remove(ROOT_NBT)
        } catch (e: Exception) {
            throw IllegalStateException("Failed to save entity ${entity.id} (${entity.uuid})", e)
        }
    }

    private fun CompoundTag.sceneTag(): CompoundTag? {
        val scene = get(MODEL_SCENE_NBT) ?: return null
        require(scene is CompoundTag) { "Expected a scene compound" }
        return scene
    }

    /** Diagnose incompatible placements before the entity loader discards the exception context. */
    internal fun reportInvalidScene(tag: CompoundTag, kind: String, id: String?, uuid: UUID) {
        val root = tag.compoundOrNull(ROOT_NBT) ?: return
        try {
            root.sceneTag()?.let(SceneWorldData::validate)
        } catch (error: IllegalArgumentException) {
            HollowEngine.LOGGER.warn(
                "Invalid saved scene for {} '{}' ({}). Record retained. {}",
                kind, id ?: "<unnamed>", uuid, error.message,
            )
        }
    }

    fun loadEntity(entity: Entity, tag: CompoundTag) {
        val root = tag.compoundOrNull(ROOT_NBT) ?: return
        val data = root.compoundOrNull(DATA_NBT)
        val modelScene = root.sceneTag()
        if (data == null && modelScene == null) return
        modelScene?.let(SceneWorldData::validate)
        val state = state(entity)
        if (data != null) {
            state.data.load(data)
            state.data.loadSyncPolicies(readSyncPolicies(root.compoundOrNull(DATA_SYNC_NBT)))
        }
        if (modelScene != null) {
            state.loadScene(modelScene)
            if (entity is WorldObjectEntity) entity.restorePlacement(tag, state.sceneObjectOrNull)
        }
    }

    private fun writeSyncPolicies(root: CompoundTag, policies: Map<String, Sync>) {
        if (policies.isEmpty()) return
        root.put(DATA_SYNC_NBT, CompoundTag().apply {
            policies.forEach { (name, sync) -> putString(name, sync.name) }
        })
    }

    private fun readSyncPolicies(saved: CompoundTag?): Map<String, Sync> {
        if (saved == null) return emptyMap()
        return saved.allKeys.mapNotNull { name ->
            val sync = runCatching { Sync.valueOf(saved.getString(name)) }.getOrNull() ?: return@mapNotNull null
            if (sync == Sync.NEVER) null else name to sync
        }.toMap()
    }

    fun onSetLevel(entity: Entity, newLevel: Level) {
        relocateStateToLevel(entity, newLevel)
    }

    fun onRemove(entity: Entity) {
        val level = entity.level()
        val state = levelState(level).byUuid[entity.uuid] ?: return
        if (state.entity !== entity) return

        val transfer = sideState(level).transferringEntityUuids.remove(entity.uuid)
        if (transfer || entity is Player) cacheForTransfer(level, entity.uuid, state)

        levelState(level).byUuid.remove(entity.uuid)
        state.scope.cancel()
        state.closeRuntime()
        EntityStateSync.forget(entity)

        if (!level.isClientSide) AIComponentSystems.cleanup(entity)
    }

    fun cloneOwnedState(old: Entity, new: Entity, dropLooseOnDeath: Boolean) {
        val source = existingState(old)
        val cached = if (source == null) takePendingTransfer(old.level(), old.uuid) else null
        if (source == null && cached == null) return

        val data = source?.dataOrNull ?: cached?.data
        val scene = source?.transferScene() ?: cached?.modelScene

        val target = state(new)
        target.acceptTransfer(scene)
        if (dropLooseOnDeath) target.sceneOrNull?.let { scene ->
            for ((id, component) in scene.components) if (ComponentRegistry.isLooseOnDeath(component)) scene.detach(id)
            for (root in scene.children) root.stripLooseOnDeath()
        }
        data?.takeUnless { it.isEmpty() }?.let(target::adoptData)
    }

    fun onDimensionChanged(old: Entity, new: Entity, from: Level, to: Level) {
        sideState(from).transferringEntityUuids += old.uuid
        stateOrNull(from, old.uuid)?.let { state ->
            cacheForTransfer(from, old.uuid, state)
            levelState(from).byUuid.remove(old.uuid)
            state.scope.cancel()
            state.closeRuntime()
        }
        restoreFromTransfer(to, new.uuid, state(new))
    }

    fun onPlayerDimensionChanged(player: Player, from: Level, to: Level) {
        stateOrNull(from, player.uuid)?.let { cacheForTransfer(from, player.uuid, it) }
        restoreFromTransfer(to, player.uuid, state(player))
    }

    private fun cacheForTransfer(level: Level, uuid: UUID, state: HollowAttachments) {
        val data = state.dataOrNull?.takeUnless { it.isEmpty() }
        val scene = state.transferScene()
        if (data == null && scene == null) sideState(level).pendingByEntityUuid.remove(uuid)
        else sideState(level).pendingByEntityUuid[uuid] = PendingTransfer(data, scene)
    }

    /** Takes what [cacheForTransfer] left for [uuid], so only one instance can claim it. */
    private fun takePendingTransfer(level: Level, uuid: UUID): PendingTransfer? =
        synchronized(sideTransferState) { sideState(level).pendingByEntityUuid.remove(uuid) }

    private fun restoreFromTransfer(level: Level, uuid: UUID, target: HollowAttachments) {
        takePendingTransfer(level, uuid)?.let { cached ->
            target.acceptTransfer(cached.modelScene)
            cached.data?.let(target::adoptData)
        }
        sideState(level).transferringEntityUuids.remove(uuid)
    }

    private fun relocateStateToLevel(entity: Entity, newLevel: Level) {
        val target = levelState(newLevel).byUuid
        synchronized(levelStates) {
            levelStates.entries.forEach { (level, state) ->
                if (level === newLevel || level.isClientSide != newLevel.isClientSide) return@forEach
                val moved = state.byUuid.remove(entity.uuid) ?: return@forEach
                target[entity.uuid] = if (moved.entity !== entity) rebind(moved, entity) else moved
            }
        }
        if (!newLevel.isClientSide && entity.level() === newLevel) {
            target[entity.uuid]?.takeIf { it.entity === entity }?.sceneOrNull?.let(NodeScriptRuntime::activatePending)
        }
    }

    private fun stateOrNull(level: Level, uuid: UUID): HollowAttachments? =
        synchronized(levelStates) { levelStates[level]?.byUuid?.get(uuid) }

    /**
     * What [entity] is reading and writing right now, creating nothing.
     *
     * Addressing attachments by uuid answers for whichever instance the level holds, which is not this
     * one while it is still being built. Everything that takes an entity has to resolve them the same
     * way its writes do, or a caller ends up reading an empty set and putting it back.
     */
    private fun existingState(entity: Entity): HollowAttachments? =
        entity.detachedState ?: stateOrNull(entity.level(), entity.uuid)

    /**
     * The entity's attachments, including pendingByEntityUuid by cloned/died player.
     */
    private fun resolveState(entity: Entity): HollowAttachments? {
        existingState(entity)?.let { return it }
        val pending = synchronized(sideTransferState) {
            sideState(entity.level()).pendingByEntityUuid.containsKey(entity.uuid)
        }
        return if (pending) state(entity) else null
    }

    private fun state(entity: Entity): HollowAttachments {
        stateOrNull(entity.level(), entity.uuid)?.let { if (it.entity === entity) return it }
        if (entity.isInLevel) return promote(entity)
        return entity.detachedState ?: createState(entity).also { entity.detachedState = it }
    }

    /**
     * Applies attachments to [entity], which the level holds.
     */
    private fun promote(entity: Entity): HollowAttachments = synchronized(levelStates) {
        val map = levelState(entity.level()).byUuid
        val previous = map[entity.uuid]
        if (previous?.entity === entity) return@synchronized previous

        val loaded = entity.detachedState?.also { entity.detachedState = null }
        val state = when {
            loaded != null -> loaded.also {
                previous?.scope?.cancel()
                previous?.closeRuntime()
            }
            previous != null -> rebind(previous, entity)
            else -> createState(entity)
        }
        map[entity.uuid] = state
        state
    }.also { state ->
        if (!entity.level().isClientSide) state.sceneOrNull?.let(NodeScriptRuntime::activatePending)
    }

    private val Entity.isInLevel: Boolean get() = level().getEntity(id) === this

    private fun createState(entity: Entity): HollowAttachments =
        HollowAttachments(entity).also { restoreFromTransfer(entity.level(), entity.uuid, it) }

    private fun rebind(source: HollowAttachments, entity: Entity): HollowAttachments {
        val scene = source.transferScene()
        source.scope.cancel()
        source.closeRuntime()
        return source.rebindTo(entity, scene)
    }

    private fun levelState(level: Level): LevelEntityState = synchronized(levelStates) {
        levelStates.computeIfAbsent(level) { LevelEntityState() }
    }

    private fun sideState(level: Level): SideTransferState = synchronized(sideTransferState) {
        sideTransferState.computeIfAbsent(level.isClientSide) { SideTransferState() }
    }

    private fun CompoundTag.compoundOrNull(key: String): CompoundTag? =
        takeIf { it.contains(key, Tag.TAG_COMPOUND.toInt()) }?.getCompound(key)
}
