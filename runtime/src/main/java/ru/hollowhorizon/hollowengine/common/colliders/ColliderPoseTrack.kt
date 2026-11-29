package ru.hollowhorizon.hollowengine.common.colliders

import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.AABB
import ru.hollowhorizon.hollowengine.client.models.internal.ModelSceneInstance
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.ModelAnimator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePipeline
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePriorities
import ru.hollowhorizon.hollowengine.client.models.internal.animator.fillAnimationVariables
import ru.hollowhorizon.hollowengine.client.models.internal.animator.poseContributor
import ru.hollowhorizon.hollowengine.client.models.internal.v2.applyRigConstraintsToPose
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.models.Animator
import ru.hollowhorizon.hollowengine.common.models.MontageScenePlayer
import ru.hollowhorizon.hollowengine.common.models.activeAnimatorLayersFor
import ru.hollowhorizon.hollowengine.common.models.activeMontageLayersFor
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import java.util.IdentityHashMap

/**
 * Evaluates animation, montages (including windowed `MontageSceneOp`s), and native `IkChain` constraints
 * directly onto a live [ModelSceneInstance] subtree.
 */
internal class ServerModelPoseDriver {
    private val pipeline = PosePipeline()
    private val baseAnimator = ModelAnimator()
    private val extraLayersAnimator = ModelAnimator()
    private val montageAnimator = ModelAnimator()
    private val montagePlayer = MontageScenePlayer()
    private val context = AnimatorEvaluationContext()
    private var activeInstance: ModelSceneInstance? = null

    init {
        pipeline.register(baseAnimator, baseAnimator.asContributor(PosePriorities.ANIMATOR))
        pipeline.register(extraLayersAnimator, extraLayersAnimator.asContributor(PosePriorities.EXTRA_LAYERS))
        pipeline.register(montageAnimator, montageAnimator.asContributor(PosePriorities.MONTAGE))
        pipeline.register(
            montagePlayer,
            poseContributor(PosePriorities.MONTAGE + 1) { target, evalContext ->
                val modelRoot = target.root ?: return@poseContributor
                montagePlayer.apply(modelRoot, target, evalContext.montages)
            },
        )
        pipeline.register(
            AUTHORED_CONSTRAINTS_KEY,
            poseContributor(PosePriorities.CONSTRAINT, { activeInstance != null }) { _, _ ->
                activeInstance?.applyAuthoredConstraints()
            },
        )
        pipeline.register(
            IK_CONSTRAINTS_KEY,
            poseContributor(PosePriorities.IK, { activeInstance != null }) { _, evalContext ->
                activeInstance?.let { applyRigConstraintsToPose(it.poseNodes, evalContext) }
            },
        )
    }

    fun update(
        entity: Entity?,
        root: SceneObject,
        modelRoot: SceneObject,
        instance: ModelSceneInstance,
        baseAnimatorSpec: Animator?,
        gameTime: Long = entity?.level()?.gameTime ?: 0L,
        partialTick: Float = 1f,
    ) {
        instance.resetPose()
        baseAnimator.configure(baseAnimatorSpec)
        extraLayersAnimator.configureLayers(root.activeAnimatorLayersFor(modelRoot))
        montageAnimator.configureLayers(root.activeMontageLayersFor(modelRoot))
        fillAnimationVariables(context, entity, partialTick, gameTime)
        context.modelToWorld = entity?.let { resolveNodeWorldTransform(it, partialTick) }
        activeInstance = instance
        val poseTarget = instance.poseTarget()
        pipeline.evaluate(poseTarget, context)
        activeInstance = null
    }

    fun reset() {
        montagePlayer.clear()
        pipeline.resetTiming()
        activeInstance = null
    }

    private companion object {
        val AUTHORED_CONSTRAINTS_KEY = Any()
        val IK_CONSTRAINTS_KEY = Any()
    }
}

/**
 * Tick-by-tick collider history for one entity read directly from its live [SceneObject] hierarchy.
 */
internal class EntityColliderTrack(
    private val historyTicks: Int,
    private val poseBeforeRead: (Entity, SceneObject, MutableMap<SceneObject, ServerModelPoseDriver>) -> Unit,
) : AutoCloseable {
    private val modelDrivers = IdentityHashMap<SceneObject, ServerModelPoseDriver>()
    private var posedAt = Long.MIN_VALUE

    val history = ArrayDeque<List<EntityCollider>>()

    /** Everything the colliders cover this tick, or null when the entity has none. */
    var bounds: AABB? = null
        private set

    fun advance(entity: Entity) {
        val now = entity.level().gameTime
        if (posedAt == now && history.isNotEmpty()) return
        posedAt = now

        val root = entity.sceneObjectOrNull ?: return
        poseBeforeRead(entity, root, modelDrivers)
        val combined = root.placeSceneColliders(hostLinearMatrix(entity, 1f), hostPosition(entity, 1f))
        val placed = applyOverrides(entity, combined)
        bounds = placed.map { it.volume.bounds }.reduceOrNull(AABB::minmax)
        history.addFirst(placed)
        while (history.size > historyTicks) history.removeLast()
    }

    override fun close() {
        for (driver in modelDrivers.values) driver.reset()
        modelDrivers.clear()
        history.clear()
        bounds = null
    }
}

/**
 * An [EntityColliderTrack] per entity, kept in its runtime attachments while it holds active colliders or animations.
 */
internal class ColliderPoseTracks(
    private val historyTicks: Int,
    private val shouldTrack: (entity: Entity, root: SceneObject) -> Boolean,
    private val poseBeforeRead: (Entity, SceneObject, MutableMap<SceneObject, ServerModelPoseDriver>) -> Unit,
) {
    /**
     * The track of [entity], or null when nothing in its scene needs posing or collision history.
     * Only the tick poses it again with [advance]: callers asking mid-tick see the last recorded poses.
     */
    fun track(entity: Entity, advance: Boolean = false): EntityColliderTrack? {
        val root = entity.sceneObjectOrNull
        val existingRuntime = AttachmentRegistry.attachmentsOrNull(entity)?.runtime
        if (root == null || !shouldTrack(entity, root)) {
            existingRuntime?.remove(this)
            return null
        }

        val runtime = AttachmentRegistry.attachments(entity).runtime
        val track = runtime.getOrPut(this) {
            EntityColliderTrack(historyTicks, poseBeforeRead)
        }
        if (advance || track.history.isEmpty()) {
            track.advance(entity)
        }
        return track
    }
}
