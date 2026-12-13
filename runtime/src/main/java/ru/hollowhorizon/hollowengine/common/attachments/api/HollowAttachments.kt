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
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.util.*

internal val ENTITY_SCENE_ROOT_ID: UUID = UUID(0L, 1L)

internal class SceneTransfer(val tree: CompoundTag, val variant: SceneWorldVariant?, val unresolved: CompoundTag?)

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
    private var sceneRoot: SceneObject? = null
    private var syncRevision = 0
    private val sceneSync get() = sceneObjectOrNull?.scene?.extensionOrNull(SceneFieldSync::class)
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
            val context = SceneContext.forSide(
                if (entity.level().isClientSide) LogicalSide.CLIENT else LogicalSide.SERVER,
                hostEntity = entity,
                hostScope = scope,
            )
            val created = if (entity is WorldObjectEntity) {
                Scene(context).create("object", id = entity.uuid)
            } else {
                Scene(context).create("model", ENTITY_SCENE_ROOT_ID)
            }
            if (context.side == LogicalSide.SERVER) {
                val sync = created.scene.extension(SceneFieldSync::class, ::SceneFieldSync)
                created.scene.onChanged.register { event ->
                    if (sync.record(event)) syncRevision++
                }
            }
            return created.also { sceneRoot = it }
        }

    internal val sceneRevision: Int get() = syncRevision

    internal val modelTransformOrNull: TrsTransformF?
        get() = sceneObjectOrNull?.localTransform

    internal fun setModelPose(pose: TrsTransformF?) {
        val current = sceneObjectOrNull?.persistedTransformOrNull
        if (pose == null || pose.hasIdentityPose()) {
            sceneObjectOrNull?.resetPersistedTransform()
        } else if (!pose.hasSamePoseAs(current)) {
            pose.copyValidatedPoseTo(sceneObject.persistedTransform)
        }
    }

    internal fun sceneBaseline() = sceneObjectOrNull?.let { sceneSync?.baseline(it) }

    internal fun takeModelSceneChange() = sceneObjectOrNull?.let { sceneSync?.drain(it) }

    internal fun savedScene() = sceneObjectOrNull?.let(SceneWorldData::write)

    internal fun restoreScene(data: CompoundTag) = SceneWorldData.apply(sceneObject, data)

    internal fun transferScene() = sceneObjectOrNull?.let { root ->
        SceneTransfer(
            SceneTreeData.writeNode(root, ComponentProjection.TRANSFER),
            root.worldVariant,
            root.scene.extensionOrNull<SceneWorldState>()?.unresolved(root),
        )
    }

    internal fun acceptTransfer(transfer: SceneTransfer?) {
        if (transfer == null && sceneObjectOrNull == null) return
        val root = sceneObject
        root.worldVariant = transfer?.variant
        if (transfer == null) {
            root.resetPersistedTransform()
            root.resetPersistedEnabled()
            root.rename(if (entity is WorldObjectEntity) "object" else "model")
        }
        root.scene.extension(::SceneWorldState).load(requireNotNull(root.createdId), transfer?.unresolved ?: CompoundTag())
        SceneTreeData.apply(root, transfer?.tree ?: CompoundTag(), syncOnly = false)
    }

    internal fun nextSceneEditSequence(): Int =
        (sceneSyncGuard ?: SceneSyncGuard().also { sceneSyncGuard = it }).nextSequence()

    internal fun acknowledgeSceneEdit(sequence: Int, serverRevision: Int) {
        sceneSyncGuard?.acknowledge(sequence, serverRevision)?.let(::applySceneUpdate)
    }

    internal fun rejectSceneEdit(sequence: Int, serverRevision: Int): Boolean =
        sceneSyncGuard?.reject(sequence, serverRevision) ?: true

    internal fun receiveSyncedScene(data: SceneSyncUpdate?, revision: Int) {
        if (data == null && sceneObjectOrNull == null) return
        val update = data ?: SceneSyncUpdate(CompoundTag())
        val guard = sceneSyncGuard
        applySceneUpdate(if (guard == null) update else guard.receiveSync(update, revision) ?: return)
    }

    internal fun tickSceneSyncGuard() {
        sceneSyncGuard?.tick()?.let(::applySceneUpdate)
    }

    internal fun applySceneUpdate(update: SceneSyncUpdate) {
        update.tree?.let { SceneTreeData.apply(sceneObject, it, syncOnly = true) }
        sceneObjectOrNull?.let(update::applyFields)
        if (update.tree != null) (entity as? WorldObjectEntity)?.onComponentsChanged()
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
        val root = sceneRoot ?: return
        sceneRoot = null
        try {
            root.scene.close()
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
