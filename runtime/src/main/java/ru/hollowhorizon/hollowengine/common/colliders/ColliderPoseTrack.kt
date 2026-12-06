package ru.hollowhorizon.hollowengine.common.colliders

import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.AABB
import ru.hollowhorizon.hollowengine.client.models.internal.ModelSceneInstance
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.ModelAnimator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePipeline
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePriorities
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.client.models.internal.animator.fillAnimationVariables
import ru.hollowhorizon.hollowengine.client.models.internal.animator.poseContributor
import ru.hollowhorizon.hollowengine.client.models.internal.v2.applyRigConstraintsToPose
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.animation.AnimationScenePlayer
import ru.hollowhorizon.hollowengine.common.models.Animator
import ru.hollowhorizon.hollowengine.common.models.activeAnimatorLayersFor
import ru.hollowhorizon.hollowengine.common.scene.SceneConstraintSolver
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Evaluates animation layers (including `.anim` sceneOps/properties) and native `IkChain` constraints
 * directly onto a live [ModelSceneInstance] subtree.
 */
internal class ServerModelPoseDriver {
    private val pipeline = PosePipeline()
    private val baseAnimator = ModelAnimator()
    private val extraLayersAnimator = ModelAnimator()
    private val scenePlayer = AnimationScenePlayer()
    private val context = AnimatorEvaluationContext()
    private var activeInstance: ModelSceneInstance? = null
    private var activeModelRoot: SceneObject? = null
    private var activeGameTime: Long = Long.MIN_VALUE
    private var cachedPlainTarget: PoseTarget? = null
    private var cachedPlainRevision: Int = Int.MIN_VALUE

    init {
        pipeline.register(baseAnimator, baseAnimator.asContributor(PosePriorities.ANIMATOR))
        pipeline.register(extraLayersAnimator, extraLayersAnimator.asContributor(PosePriorities.EXTRA_LAYERS))
        pipeline.register(
            scenePlayer,
            poseContributor(PosePriorities.SCENE_POSE) { target, evalContext ->
                val modelRoot = activeModelRoot ?: target.root ?: return@poseContributor
                scenePlayer.apply(modelRoot, target, evalContext.animations)
            },
        )
        pipeline.register(
            CHILD_OF_CONSTRAINTS_KEY,
            poseContributor(PosePriorities.CONSTRAINT, { activeModelRoot != null }) { target, _ ->
                val modelRoot = activeModelRoot ?: return@poseContributor
                SceneConstraintSolver.evaluateScene(modelRoot.scene, target, activeGameTime)
            },
        )
        pipeline.register(
            AUTHORED_CONSTRAINTS_KEY,
            poseContributor(PosePriorities.CONSTRAINT + 1, { activeInstance != null }) { _, _ ->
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

    internal class PendingPose(
        val driver: ServerModelPoseDriver,
        val modelRoot: SceneObject,
        val instance: ModelSceneInstance?,
        val poseTarget: PoseTarget,
        val gameTime: Long,
    )

    fun update(
        entity: Entity?,
        root: SceneObject,
        modelRoot: SceneObject,
        instance: ModelSceneInstance?,
        baseAnimatorSpec: Animator?,
        gameTime: Long = entity?.level()?.gameTime ?: 0L,
        partialTick: Float = 1f,
    ) {
        SceneConstraintSolver.clearAppliedBeforeAnimation(modelRoot.scene)
        val pending = beginPreConstraint(entity, root, modelRoot, instance, baseAnimatorSpec, gameTime, partialTick)
        if (SceneConstraintSolver.needsEvaluation(modelRoot)) {
            SceneConstraintSolver.evaluateScene(
                scene = modelRoot.scene,
                poseTarget = pending.poseTarget,
                frameToken = gameTime,
            )
        }
        finishPostConstraint(pending)
    }

    internal fun prepareAndReset(
        entity: Entity?,
        root: SceneObject,
        modelRoot: SceneObject,
        instance: ModelSceneInstance?,
        baseAnimatorSpec: Animator?,
        gameTime: Long = entity?.level()?.gameTime ?: 0L,
        partialTick: Float = 1f,
    ): PendingPose {
        val poseTarget = if (instance != null) {
            instance.resetPose()
            instance.poseTarget()
        } else {
            val target = plainTargetFor(modelRoot)
            target.resetPose()
            target
        }
        baseAnimator.configure(baseAnimatorSpec)
        extraLayersAnimator.configureLayers(root.activeAnimatorLayersFor(modelRoot))
        fillAnimationVariables(context, entity, partialTick, gameTime)
        context.modelToWorld = entity?.let { resolveNodeWorldTransform(it, partialTick) }
        activeInstance = instance
        activeModelRoot = modelRoot
        activeGameTime = gameTime
        pipeline.prepare(poseTarget, context)
        return PendingPose(this, modelRoot, instance, poseTarget, gameTime)
    }

    internal fun evaluatePreConstraint(pending: PendingPose) {
        activeInstance = pending.instance
        activeModelRoot = pending.modelRoot
        activeGameTime = pending.gameTime
        pipeline.evaluateRange(
            target = pending.poseTarget,
            context = context,
            maxPriority = PosePriorities.CONSTRAINT - 1,
        )
    }

    internal fun beginPreConstraint(
        entity: Entity?,
        root: SceneObject,
        modelRoot: SceneObject,
        instance: ModelSceneInstance?,
        baseAnimatorSpec: Animator?,
        gameTime: Long = entity?.level()?.gameTime ?: 0L,
        partialTick: Float = 1f,
    ): PendingPose = prepareAndReset(entity, root, modelRoot, instance, baseAnimatorSpec, gameTime, partialTick).also {
        evaluatePreConstraint(it)
    }

    internal fun finishPostConstraint(pending: PendingPose) {
        activeInstance = pending.instance
        activeModelRoot = pending.modelRoot
        activeGameTime = pending.gameTime
        pipeline.evaluateRange(
            target = pending.poseTarget,
            context = context,
            minPriority = PosePriorities.CONSTRAINT,
            skipKey = CHILD_OF_CONSTRAINTS_KEY,
        )
        activeInstance = null
        activeModelRoot = null
        activeGameTime = Long.MIN_VALUE
    }

    fun reset() {
        scenePlayer.clear()
        pipeline.resetTiming()
        cachedPlainTarget?.resetPose()
        cachedPlainTarget = null
        cachedPlainRevision = Int.MIN_VALUE
        activeInstance = null
        activeModelRoot = null
        activeGameTime = Long.MIN_VALUE
    }

    private fun plainTargetFor(targetRoot: SceneObject): PoseTarget {
        val current = cachedPlainTarget
        if (current != null && cachedPlainRevision == targetRoot.branchRevision) return current
        current?.resetPose()
        return PoseTarget.forHierarchy(targetRoot).also {
            cachedPlainTarget = it
            cachedPlainRevision = targetRoot.branchRevision
        }
    }

    private companion object {
        val CHILD_OF_CONSTRAINTS_KEY = Any()
        val AUTHORED_CONSTRAINTS_KEY = Any()
        val IK_CONSTRAINTS_KEY = Any()
    }
}

internal data class ServerPoseRequest(
    val driver: ServerModelPoseDriver,
    val entity: Entity?,
    val root: SceneObject,
    val modelRoot: SceneObject,
    val instance: ModelSceneInstance?,
    val baseAnimatorSpec: Animator?,
)

/**
 * Evaluates all server-side model and standalone animator drivers in one scene in deterministic phases:
 * 0) restore prior-frame [ChildOfConstraint] transient poses before animation resets,
 * 1) animator + extra layers + scene overrides for all mounted models and standalone animator targets,
 * 2) one scene-wide [SceneConstraintSolver.evaluateScene] pass (including plain siblings),
 * 3) authored model constraints + IK for all mounted models.
 */
internal object ServerScenePosePhaser {
    fun poseScene(
        sceneRoot: SceneObject,
        requests: List<ServerPoseRequest>,
        gameTime: Long,
        partialTick: Float = 1f,
    ) {
        if (sceneRoot.isRemoved || sceneRoot.scene.isClosed) return
        if (requests.isNotEmpty()) {
            SceneConstraintSolver.clearAppliedBeforeAnimation(sceneRoot.scene)
        }
        val pending = ArrayList<ServerModelPoseDriver.PendingPose>(requests.size)
        val touchedByAnimation = Collections.newSetFromMap(IdentityHashMap<SceneObject, Boolean>())

        for (request in requests) {
            val handle = request.driver.prepareAndReset(
                entity = request.entity,
                root = request.root,
                modelRoot = request.modelRoot,
                instance = request.instance,
                baseAnimatorSpec = request.baseAnimatorSpec,
                gameTime = gameTime,
                partialTick = partialTick,
            )
            pending += handle
            touchedByAnimation.addAll(handle.poseTarget.poseNodesByIndex.values)
        }

        for (handle in pending) {
            handle.driver.evaluatePreConstraint(handle)
        }

        if (SceneConstraintSolver.needsEvaluation(sceneRoot)) {
            SceneConstraintSolver.evaluateScene(
                scene = sceneRoot.scene,
                frameToken = gameTime,
                touchedNodes = touchedByAnimation,
            )
        }

        for (handle in pending) {
            handle.driver.finishPostConstraint(handle)
        }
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
