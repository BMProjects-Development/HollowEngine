package ru.hollowhorizon.hollowengine.common.attachments.api

import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CoroutineScope
import net.minecraft.nbt.CompoundTag
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.attachments.sync.EntityStateSync
import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneFieldSync
import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneSyncGuard
import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneSyncUpdate
import ru.hollowhorizon.hollowengine.common.coroutines.EntityScope
import ru.hollowhorizon.hollowengine.common.data.NbtDataStore
import ru.hollowhorizon.hollowengine.common.data.Sync
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.*

internal val ENTITY_SCENE_ROOT_ID: UUID = UUID(0L, 1L)

internal class SceneTransfer(
    val primary: String?,
    val prefab: ScenePrefab,
    val source: SceneSource?,
    val ownerVariant: SceneWorldVariant?,
    val linkedOverrides: CompoundTag?,
    val variants: Map<String, SceneWorldVariant>,
    val unresolved: Map<String?, CompoundTag>,
)

/**
 * Everything attached to one entity, under one owner:
 * - [sceneObject] holds the entity's scene tree and components (including synced `@Syncable` state).
 * - [data] is the script-owned storage, addressed by entity so one script can read what another left.
 * - [runtime] is transient runtime state tied to this entity instance and never saved or synced.
 */
class HollowAttachments internal constructor(entity: Entity) {
    var entity: Entity = entity
        internal set

    val scope: CoroutineScope = EntityScope(entity)

    private var dataStore: NbtDataStore? = null
    private var runtimeState: RuntimeAttachments? = null
    private var ownedScene: Scene? = null
    private var sceneRoot: SceneObject? = null
    private var syncRevision = 0
    internal val sceneOrNull get() = ownedScene?.takeUnless { it.isClosed }
    private val sceneSync get() = sceneOrNull?.extensionOrNull(SceneFieldSync::class)
    val scenePending get() = sceneSync?.pending == true
    private var sceneSyncGuard: SceneSyncGuard? = null

    /** The entity's root [SceneObject], or null if it has not been created or has been removed. */
    val sceneObjectOrNull: SceneObject? get() = sceneRoot?.takeUnless { it.isRemoved }

    /** The entity's root [SceneObject], created on first use. */
    val sceneObject: SceneObject
        get() {
            sceneObjectOrNull?.let { return it }
            if (entity is WorldObjectEntity) {
                check(!entity.isRemoved) { "Cannot create a scene for a removed world object" }
            }
            val name = if (entity is WorldObjectEntity) "object" else "model"
            return (scene.children.find { it.name == name } ?: scene.create(name)).also { sceneRoot = it }
        }

    val scene: Scene
        get() {
            sceneOrNull?.let { return it }
            check(entity !is WorldObjectEntity || !entity.isRemoved) { "Cannot create a scene for a removed world object" }
            val context = SceneContext.forSide(
                if (entity.level().isClientSide) LogicalSide.CLIENT else LogicalSide.SERVER,
                hostEntity = entity,
                hostScope = scope,
            )
            val host = entity
            val view = if (host is WorldObjectEntity && context.side == LogicalSide.CLIENT) {
                SceneFollowView(context::worldSpace) { host.acceptedLink }
            } else null
            val created = Scene(context, view)
            if (context.side == LogicalSide.SERVER) {
                val sync = created.extension(SceneFieldSync::class, ::SceneFieldSync)
                created.onChanged.register { event ->
                    if (sync.record(event)) syncRevision++
                }
            }
            return created.also { ownedScene = it }
        }

    internal val sceneRevision: Int get() = syncRevision

    internal fun sceneBaseline() = sceneOrNull?.let { sceneSync?.baseline(it, sceneObjectOrNull) }
    internal fun takeModelSceneChange() = sceneOrNull?.let { sceneSync?.drain(it, sceneObjectOrNull) }

    internal fun savedScene() = sceneOrNull?.let { SceneWorldData.write(it, sceneObjectOrNull) }

    internal fun loadScene(data: CompoundTag) {
        SceneWorldData.apply(scene, data)
        sceneRoot = scene.children.find { it.name == data.getString("primary") }
    }

    internal fun transferScene() = sceneOrNull?.let { owner ->
        val state = owner.extensionOrNull<SceneWorldState>()
        SceneTransfer(
            sceneObjectOrNull?.name, PrefabPlacement.capture(owner, ComponentProjection.TRANSFER),
            owner.sceneSource, state?.ownerVariant, state?.linkedOverrides?.copy(),
            owner.children.mapNotNull { root -> root.worldVariant?.let { root.name to it } }.toMap(),
            buildMap {
                state?.unresolved(owner)?.let { put(null, it) }
                for (root in owner.children) state?.unresolved(root)?.let { put(root.name, it) }
            },
        )
    }

    internal fun acceptTransfer(transfer: SceneTransfer?) {
        if (transfer == null && sceneOrNull == null) return
        val owner = scene
        owner.loadComponents {
            if (transfer?.source == null) owner.setSceneSource(null)
            else {
                owner.prefabMount.source = transfer.source
                owner.reloadSceneSource()
            }
            PrefabPlacement.replace(owner, transfer?.prefab ?: ScenePrefab.of(ownerType = PrefabOwner.SCENE))
            sceneRoot = owner.children.find { it.name == transfer?.primary }
            val state = owner.extension(::SceneWorldState)
            state.ownerVariant = transfer?.ownerVariant
            state.linkedOverrides = transfer?.linkedOverrides?.copy() ?: CompoundTag()
            state.restoreLinked(owner)
            state.load(owner, transfer?.unresolved?.get(null) ?: CompoundTag())
            owner.extensionOrNull<ComponentLoad>()?.restoreWorld(owner)
            for (root in owner.children) {
                root.worldVariant = transfer?.variants?.get(root.name)
                state.load(root, transfer?.unresolved?.get(root.name) ?: CompoundTag())
                state.requestRestore(root)
            }
        }
    }

    internal fun nextSceneEditSequence(): Int =
        (sceneSyncGuard ?: SceneSyncGuard().also { sceneSyncGuard = it }).nextSequence()

    internal fun acknowledgeSceneEdit(sequence: Int, serverRevision: Int) {
        sceneSyncGuard?.acknowledge(sequence, serverRevision)?.let(::applySceneUpdate)
    }

    internal fun rejectSceneEdit(sequence: Int, serverRevision: Int): Boolean =
        sceneSyncGuard?.reject(sequence, serverRevision) ?: true

    internal fun receiveSyncedScene(data: SceneSyncUpdate?, revision: Int) {
        if (data == null && sceneOrNull == null) return
        val update = data ?: SceneSyncUpdate(nodes = emptyList())
        val guard = sceneSyncGuard
        applySceneUpdate(if (guard == null) update else guard.receiveSync(update, revision) ?: return)
    }

    internal fun tickSceneSyncGuard() {
        sceneSyncGuard?.tick()?.let(::applySceneUpdate)
    }

    internal fun applySceneUpdate(update: SceneSyncUpdate) {
        update.applyTo(scene)
        if (update.nodes != null) sceneRoot = scene.children.find { it.name == update.primary }
        if (update.nodes != null || update.components.isNotEmpty()) (entity as? WorldObjectEntity)?.onComponentsChanged()
    }

    /** The script storage, or null when nothing has ever been written to it. Creates nothing. */
    val dataOrNull: NbtDataStore? get() = dataStore

    val data: NbtDataStore get() = dataStore ?: createDataStore().also { dataStore = it }

    /**
     * State that lives exactly as long as this entity: drawn models, their animators, anything else
     * worth keeping while it exists. Never saved, never synced, gone when the entity is removed.
     */
    val runtime: RuntimeAttachments get() = runtimeState ?: RuntimeAttachments().also { runtimeState = it }

    internal fun pruneInvalidRuntime() {
        runtimeState?.pruneInvalid()
    }

    internal fun closeScene() {
        val root = ownedScene ?: return
        ownedScene = null
        sceneRoot = null
        try {
            root.close()
        } catch (exception: Exception) {
            HollowEngine.LOGGER.error("Could not close scene for entity {} ({})", entity.id, entity.uuid, exception)
        }
    }

    internal fun closeRuntime() {
        val previous = runtimeState
        runtimeState = null
        try {
            previous?.close()
        } finally {
            closeScene()
        }
    }

    /**
     * Rises with every batch [EntityStateSync] sends for this entity on the server, and records the last
     * batch applied on the client.
     */
    var syncVersion: Long = 0L

    /** The [Sync.TRACKING] data every tracking client was last told, so a batch can carry only the difference. */
    var lastSyncedData: CompoundTag = CompoundTag()

    /** The [Sync.OWNER] data the entity itself was last told, sent to nobody else. */
    var lastSyncedOwnerData: CompoundTag = CompoundTag()

    /**
     * The client copy holds each key in Compose state, so a screen that reads `entity.data[Key]`
     * recomposes when the value the server sent for it changes.
     */
    private fun createDataStore(): NbtDataStore =
        NbtDataStore(if (entity.level().isClientSide) mutableStateMapOf() else LinkedHashMap()).also { store ->
                store.onChange = { EntityStateSync.markDirty(entity) }
            }

    internal fun adoptData(store: NbtDataStore?) {
        dataStore = store?.also { it.onChange = { EntityStateSync.markDirty(entity) } }
    }

    /**
     * Rebinds this attachment set to a new instance of the same entity. The scope is not carried over:
     * the old one is canceled by the caller, which hands [scene] over so node script components re-attach
     * once the new instance joins a level.
     */
    internal fun rebindTo(newEntity: Entity, scene: SceneTransfer?): HollowAttachments =
        HollowAttachments(newEntity).also { target ->
            target.acceptTransfer(scene)
            target.adoptData(dataStore)
            target.syncVersion = syncVersion
            target.lastSyncedData = lastSyncedData
            target.lastSyncedOwnerData = lastSyncedOwnerData
        }
}

/** The entity's root [SceneObject], created on first access. */
val Entity.sceneObject: SceneObject get() = AttachmentRegistry.attachments(this).sceneObject

/** The entity's root [SceneObject], or null when it has not been created or has been removed. */
val Entity.sceneObjectOrNull: SceneObject? get() = AttachmentRegistry.attachmentsOrNull(this)?.sceneObjectOrNull

/** The model's local pose lives on this node. Entity position still comes from Minecraft. */
val Entity.modelNode: SceneObject get() = sceneObject
