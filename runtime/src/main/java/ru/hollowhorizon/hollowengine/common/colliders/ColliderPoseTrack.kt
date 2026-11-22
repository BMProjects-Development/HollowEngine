package ru.hollowhorizon.hollowengine.common.colliders

import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.AABB
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.animator.*
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.models.Animator
import ru.hollowhorizon.hollowengine.common.models.ModelRig
import ru.hollowhorizon.hollowengine.common.models.activeAnimatorLayersFor
import ru.hollowhorizon.hollowengine.common.models.activeMontageLayersFor
import ru.hollowhorizon.hollowengine.common.models.withMontages
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.scene.SceneModelRef
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.SceneTransformParent
import ru.hollowhorizon.hollowengine.common.scene.hasIdentityPose
import ru.hollowhorizon.hollowengine.common.scene.hasSamePoseAs
import ru.hollowhorizon.hollowengine.common.scene.sceneModels
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.util.UUID

/** What a side poses a model's colliders from: the model's rig file, the animator it wears, and the model. */
class ColliderPoseAssets(val rig: ModelRig, val animator: Animator?, val model: Model)

/**
 * The skeleton of one mounted model and of the models hung on it, posed once a tick by the animator
 * the client draws with.
 */
internal class ColliderPoseTrack(
    val assets: ColliderPoseAssets,
    /** What the entity hangs on its model, over the rig file; a track is made again when it changes. */
    val own: ModelRig,
    private val assetsOf: (String) -> ColliderPoseAssets?,
    private val logicalSide: LogicalSide,
    val owner: SceneObject? = null,
    private val modelName: String = "",
) : AutoCloseable {
    /** The rig before montages; what they hang on it and animate is laid over it tick by tick. */
    private val rig = assets.rig.overlay(own)
    private var current = buildScene(rig)
    private val posed: PosedModel get() = current.posed

    /** Which attachments the montages hung on the model as it was last built; see [MontageRig.key]. */
    private var montageKey: List<Any> = emptyList()
    private val pipeline = PosePipeline()
    private val baseAnimator = ModelAnimator()
    private val extraLayersAnimator = ModelAnimator()
    private val montageAnimator = ModelAnimator()
    private val context = AnimatorEvaluationContext()
    private var posedAt = Long.MIN_VALUE
    private var latestRaw: List<EntityCollider> = emptyList()

    init {
        pipeline.register(baseAnimator, baseAnimator.asContributor(PosePriorities.ANIMATOR))
        pipeline.register(extraLayersAnimator, extraLayersAnimator.asContributor(PosePriorities.EXTRA_LAYERS))
        pipeline.register(montageAnimator, montageAnimator.asContributor(PosePriorities.MONTAGE))
    }

    fun poseRaw(entity: Entity, node: SceneModelRef): List<EntityCollider> {
        val now = entity.level().gameTime
        if (posedAt == now) return latestRaw
        posedAt = now

        val local = if (owner == null) AttachmentRegistry.attachmentsOrNull(entity)?.modelTransformOrNull else null
        current.place(local)
        posed.resetPose()
        val root = entity.sceneObjectOrNull
        val targetNode = node.owner
        baseAnimator.configure(assets.animator)
        extraLayersAnimator.configureLayers(root?.activeAnimatorLayersFor(targetNode).orEmpty())
        montageAnimator.configureLayers(root?.activeMontageLayersFor(targetNode).orEmpty())
        fillAnimationVariables(context, entity, 1f)
        context.modelToWorld = resolveNodeWorldTransform(entity, 1f)
        pipeline.evaluate(current.target, context)
        val laid = rig.withMontages(context.montages)
        if (laid.key != montageKey) {
            val replacement = buildScene(laid.rig)
            replacement.place(local)
            val previous = current
            current = replacement
            montageKey = laid.key
            previous.close()
            pipeline.evaluate(current.target, context)
        } else {
            posed.rig = laid.rig
        }
        posed.applyRigPoses()
        posed.applyRigConstraints(context)
        posed.updateMatrices()

        return posed.placeColliders(hostLinearMatrix(entity, 1f), hostPosition(entity, 1f)).also {
            latestRaw = it
        }
    }

    private fun buildScene(rig: ModelRig): PosedScene {
        val parent = owner?.let { node -> object : SceneTransformParent {
            override val matrix get() = node.worldTransform
            override val version get() = node.worldVersion
        } }
        val scene = Scene(SceneContext.data(logicalSide), parent)
        try {
            val root = scene.create("colliders")
            val visited = setOfNotNull(modelName.takeIf(String::isNotBlank))
            return PosedScene(root, PosedModel(assets.model, rig, root, "model", assetsOf, visited))
        } catch (exception: Exception) {
            try {
                scene.close()
            } catch (cleanup: Exception) {
                if (cleanup !== exception) exception.addSuppressed(cleanup)
            }
            throw exception
        }
    }

    override fun close() = current.close()

    private class PosedScene(val root: SceneObject, val posed: PosedModel) : AutoCloseable {
        val target = posed.poseTarget()
        fun place(value: TrsTransformF?) {
            val local = root.localTransform
            if (value == null) {
                if (!local.hasIdentityPose()) local.setIdentity()
            } else if (!local.hasSamePoseAs(value)) {
                local.set(value)
            }
        }

        override fun close() = root.scene.close()
    }
}

/**
 * Tick-by-tick collider history for one entity across all of its mounted models and any standalone
 * [Collider] components placed on non-mount [SceneObject]s.
 */
internal class EntityColliderTrack(
    private val historyTicks: Int,
    private val assetsOf: (model: String) -> ColliderPoseAssets?,
    private val posedAnyway: (model: String) -> Boolean,
    private val logicalSide: LogicalSide,
) : AutoCloseable {
    private val modelTracks = LinkedHashMap<UUID, ColliderPoseTrack>()
    private var posedAt = Long.MIN_VALUE

    val history = ArrayDeque<List<EntityCollider>>()

    /** Everything the colliders cover this tick, or null when the entity has none. */
    var bounds: AABB? = null
        private set

    fun syncModels(
        entity: Entity,
        nodes: List<SceneModelRef>,
        rigOf: (Entity, SceneModelRef) -> ModelRig,
    ): List<Pair<SceneModelRef, ColliderPoseTrack>> {
        val active = ArrayList<Pair<SceneModelRef, ColliderPoseTrack>>(nodes.size)
        val keepIds = HashSet<UUID>(nodes.size)
        for (node in nodes) {
            val need = rigOf(entity, node).hasColliders() || posedAnyway(node.model)
            val assets = if (need) assetsOf(node.model) else null
            if (assets == null) continue
            keepIds += node.id
            val own = node.rig
            var track = modelTracks[node.id]
            if (track == null || track.assets !== assets || track.own != own || track.owner !== node.owner) {
                track?.close()
                track = ColliderPoseTrack(
                    assets, own, assetsOf, logicalSide, node.owner, node.model,
                )
                modelTracks[node.id] = track
            }
            active += node to track
        }
        val iterator = modelTracks.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key !in keepIds) {
                entry.value.close()
                iterator.remove()
            }
        }
        return active
    }

    fun advance(
        entity: Entity,
        activeModels: List<Pair<SceneModelRef, ColliderPoseTrack>>,
        hasDirectColliders: Boolean,
    ) {
        val now = entity.level().gameTime
        if (posedAt == now && history.isNotEmpty()) return
        posedAt = now

        val combined = ArrayList<EntityCollider>()
        for ((node, track) in activeModels) {
            combined.addAll(track.poseRaw(entity, node))
        }
        if (hasDirectColliders) {
            val host = hostLinearMatrix(entity, 1f)
            val origin = hostPosition(entity, 1f)
            entity.sceneObjectOrNull?.let { root ->
                combined.addAll(root.placeSceneColliders(host, origin, includeModelMounts = false))
            }
        }

        val placed = applyOverrides(entity, combined)
        bounds = placed.map { it.volume.bounds }.reduceOrNull(AABB::minmax)
        history.addFirst(placed)
        while (history.size > historyTicks) history.removeLast()
    }

    override fun close() {
        for (track in modelTracks.values) track.close()
        modelTracks.clear()
    }
}

/**
 * An [EntityColliderTrack] per entity, kept in its runtime attachments and updated when its models,
 * rigs, or standalone scene colliders change.
 */
internal class ColliderPoseTracks(
    private val historyTicks: Int,
    private val assetsOf: (model: String) -> ColliderPoseAssets?,
    private val rigOf: (entity: Entity, node: SceneModelRef) -> ModelRig,
    private val posedAnyway: (model: String) -> Boolean = { false },
) {
    /**
     * The track of [entity], or null when nothing in its models or standalone scene objects needs posing.
     * Only the tick poses it again with [advance]: callers asking mid-tick see the last recorded poses.
     */
    fun track(entity: Entity, advance: Boolean = false): EntityColliderTrack? {
        val nodes = entity.sceneModels()
        val hasDirect = entity.sceneObjectOrNull?.collectSceneColliderSpecs(includeModelMounts = false)?.isNotEmpty() == true
        val existingRuntime = AttachmentRegistry.attachmentsOrNull(entity)?.runtime
        if (nodes.isEmpty() && !hasDirect) {
            existingRuntime?.remove(this)
            return null
        }

        val runtime = AttachmentRegistry.attachments(entity).runtime
        val track = runtime.getOrPut(this) {
            val side = if (entity.level().isClientSide) LogicalSide.CLIENT else LogicalSide.SERVER
            EntityColliderTrack(historyTicks, assetsOf, posedAnyway, side)
        }
        val activeModels = track.syncModels(entity, nodes, rigOf)
        if (activeModels.isEmpty() && !hasDirect) {
            runtime.remove(this)
            return null
        }
        if (advance || track.history.isEmpty()) {
            track.advance(entity, activeModels, hasDirect)
        }
        return track
    }
}
