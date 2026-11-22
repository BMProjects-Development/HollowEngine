package ru.hollowhorizon.hollowengine.common.attachments.api

import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CoroutineScope
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.attachments.binding.ROOT_COMPONENT_ID
import ru.hollowhorizon.hollowengine.common.attachments.snapshot.EntitySnapshot
import ru.hollowhorizon.hollowengine.common.attachments.sync.EntityStateSync
import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneSyncGuard
import ru.hollowhorizon.hollowengine.common.coroutines.EntityScope
import ru.hollowhorizon.hollowengine.common.data.NbtDataStore
import ru.hollowhorizon.hollowengine.common.data.Sync
import ru.hollowhorizon.hollowengine.common.entities.EntityBodies
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.SceneTreeData
import ru.hollowhorizon.hollowengine.common.scene.copyValidatedPoseTo
import ru.hollowhorizon.hollowengine.common.scene.hasIdentityPose
import ru.hollowhorizon.hollowengine.common.scene.hasSamePoseAs
import ru.hollowhorizon.hollowengine.common.scripting.nodes.EntityNodeManager
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF

/**
 * Everything attached to one entity, under one owner.
 *
 * The split between them is deliberate and stays:
 * - [components] are *data* other systems read - the renderer, the AI runtime, the client. They are the
 *   only part that goes over the network, and only when the descriptor says so.
 * - [data] is the script-owned storage, addressed by entity rather than by script on purpose, so one script
 *   can read what another left on an NPC.
 * - [nodes] are script-behavior, server-side only.
 * - [runtime] is whatever should live exactly as long as the entity and never be saved or sent.
 */
class HollowAttachments internal constructor(entity: Entity) {
    var entity: Entity = entity
        internal set

    val components = ComponentStore()
    val scope: CoroutineScope = EntityScope(entity)

    private var dataStore: NbtDataStore? = null
    private var nodeManager: EntityNodeManager? = null
    private var runtimeState: RuntimeAttachments? = null
    private var sceneRoot: SceneObject? = null
    private var observedSceneRevision = 0
    private var scenePending = false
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
            )
            val created = if (entity is WorldObjectEntity) {
                Scene(context).create("object", id = entity.uuid)
            } else {
                Scene(context).create("model", ROOT_COMPONENT_ID)
            }
            return created.also {
                sceneRoot = it
                observedSceneRevision = it.scene.revision
            }
        }

    internal val sceneRevision: Int get() = sceneObjectOrNull?.scene?.revision ?: 0

    internal val modelNodeOrNull: SceneObject? get() = sceneObjectOrNull

    internal val modelTransformOrNull: TrsTransformF?
        get() = sceneObjectOrNull?.localTransform

    /** The node that places the entity's model relative to the Minecraft entity. */
    val modelNode: SceneObject get() = sceneObject

    internal fun setModelPose(pose: TrsTransformF?) {
        val current = modelTransformOrNull
        if (pose == null || pose.hasIdentityPose()) {
            if (current != null && !current.hasIdentityPose()) current.setIdentity()
        } else if (!pose.hasSamePoseAs(current)) {
            pose.copyValidatedPoseTo(sceneObject.localTransform)
        }
    }

    /** Called also before building a batch, since scripts can change the scene directly. */
    internal fun observeModelSceneChange(): Boolean {
        val version = sceneObjectOrNull?.scene?.revision ?: 0
        if (version != observedSceneRevision) {
            observedSceneRevision = version
            scenePending = true
        }
        return scenePending
    }

    internal fun takeModelSceneChange(): CompoundTag? {
        if (!observeModelSceneChange()) return null
        val data = modelSceneData(syncOnly = true) ?: CompoundTag()
        scenePending = false
        return data
    }

    internal fun modelSceneData(syncOnly: Boolean): CompoundTag? = sceneObjectOrNull?.let {
        SceneTreeData.writeNode(it, syncOnly)
    }

    internal fun applyModelScene(data: CompoundTag?, syncOnly: Boolean) {
        if (data == null && sceneObjectOrNull == null) return
        val root = sceneObject
        if (data == null || data.isEmpty) {
            root.localTransform.setIdentity()
            root.setEnabled(true)
            root.rename(if (entity is WorldObjectEntity) "object" else "model")
        }
        SceneTreeData.apply(root, data ?: CompoundTag(), syncOnly)
    }

    internal fun nextSceneEditSequence(): Int =
        (sceneSyncGuard ?: SceneSyncGuard().also { sceneSyncGuard = it }).nextSequence()

    internal fun acknowledgeSceneEdit(sequence: Int, serverRevision: Int) {
        sceneSyncGuard?.acknowledge(sequence, serverRevision)?.let(::applySyncedScene)
    }

    internal fun rejectSceneEdit(sequence: Int, serverRevision: Int): Boolean =
        sceneSyncGuard?.reject(sequence, serverRevision) ?: true

    internal fun receiveSyncedScene(data: CompoundTag?, revision: Int) {
        if (data == null && sceneObjectOrNull == null) return
        val guard = sceneSyncGuard
        val payload = if (guard != null) {
            guard.receiveSync(data ?: CompoundTag(), revision) ?: return
        } else {
            data
        }
        applySyncedScene(payload)
    }

    internal fun tickSceneSyncGuard() {
        sceneSyncGuard?.tick()?.let(::applySyncedScene)
    }

    internal fun applySyncedScene(data: CompoundTag?) {
        applyModelScene(data, syncOnly = true)
        (entity as? WorldObjectEntity)?.onComponentsChanged()
    }

    internal fun snapshot(): EntitySnapshot? = components.snapshot(entity, modelTransformOrNull)

    /**
     * Nodes that this entity was saved with, held it until entity actually joins a level.
     */
    private var pendingNodes: CompoundTag? = null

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

    /** The node scripts attached to this entity, or null when none were ever attached. */
    val nodesOrNull: EntityNodeManager? get() = nodeManager

    val nodes: EntityNodeManager
        get() = nodeManager ?: EntityNodeManager(entity).also { nodeManager = it }

    /** What [nodes] would serialize to, without starting them. */
    internal val nodesNbt: CompoundTag? get() = nodeManager?.serialize() ?: pendingNodes

    /** Whether entity is still waiting to have its saved nodes attached. */
    internal val hasPendingNodes: Boolean get() = pendingNodes != null

    /** Remembers what [activateNodes] should attach once this entity joins a level. */
    internal fun holdNodes(tag: CompoundTag) {
        pendingNodes = tag
    }

    /** Attaches the held nodes. Called when the entity joins a level. */
    internal fun activateNodes() {
        val held = pendingNodes ?: return
        pendingNodes = null
        nodes.deserialize(held)
    }

    /**
     * Rises with every batch [EntityStateSync] sends for this entity on the server, and records the last
     * batch applied on the client.
     */
    var syncVersion: Long = 0L

    /** What the clients tracking this entity were last told, so a batch can carry only the difference. */
    var lastSyncedComponents: Map<ResourceLocation, Any> = emptyMap()

    /** The [Sync.TRACKING] data every tracking client was last told, for the same reason. */
    var lastSyncedData: CompoundTag = CompoundTag()

    /** The [Sync.OWNER] data the entity itself was last told, sent to nobody else. */
    var lastSyncedOwnerData: CompoundTag = CompoundTag()

    init {
        components.onChange = {
            runtimeState?.pruneInvalid()
            EntityStateSync.markDirty(entity)
            EntityBodies.onComponentsChanged(entity)
            (entity as? WorldObjectEntity)?.onComponentsChanged()
        }
    }

    /**
     * The client copy holds each key in Compose state, so a screen that reads `entity.data[Key]`
     * recomposes when the value the server sent for it changes.
     */
    private fun createDataStore(): NbtDataStore =
        NbtDataStore(if (entity.level().isClientSide) mutableStateMapOf() else LinkedHashMap())
            .also { store -> store.onChange = { EntityStateSync.markDirty(entity) } }

    internal fun adoptData(store: NbtDataStore?) {
        dataStore = store?.also { it.onChange = { EntityStateSync.markDirty(entity) } }
    }

    /**
     * Rebinds this attachment set to a new instance of the same entity. The scope is not carried over:
     * the old one is canceled by the caller, which hands [nodes] over as the state the new instance
     * re-attaches them from once it joins a level.
     */
    internal fun rebindTo(newEntity: Entity, nodes: CompoundTag?, scene: CompoundTag?): HollowAttachments =
        HollowAttachments(newEntity).also { target ->
            target.pendingNodes = nodes
            target.components.putAll(components.copyOf())
            target.applyModelScene(scene, syncOnly = false)
            target.adoptData(dataStore)
            target.syncVersion = syncVersion
            target.lastSyncedComponents = lastSyncedComponents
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
