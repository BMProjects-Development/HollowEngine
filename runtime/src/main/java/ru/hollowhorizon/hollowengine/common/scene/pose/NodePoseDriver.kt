package ru.hollowhorizon.hollowengine.common.scene.pose

import ru.hollowhorizon.hollowengine.client.models.internal.ModelSceneInstance
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.ModelAnimator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePipeline
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePriorities
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.client.models.internal.animator.poseContributor
import ru.hollowhorizon.hollowengine.client.models.internal.v2.applyRigConstraintsToPose
import ru.hollowhorizon.hollowengine.common.animation.AnimationScenePlayer
import ru.hollowhorizon.hollowengine.common.scene.SceneConstraintSolver
import ru.hollowhorizon.hollowengine.common.scene.SceneObject

/**
 * Per-target-node pose driver owned by [ScenePoseEngine] (or created standalone for isolated model previews/tests).
 *
 * Drives base animation, registered extra layers/montage contributors, `.anim` scene effects (`scenePlayer`),
 * authored rig constraints, and IK via [ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePipeline].
 */
internal class NodePoseDriver(
    val animator: ModelAnimator = ModelAnimator(),
    val pipeline: PosePipeline = PosePipeline(),
) {
    private val scenePlayer = AnimationScenePlayer()
    private var activeRoot: SceneObject? = null
    private var activeInstance: ModelSceneInstance? = null
    private var activeModel: ScenePoseModel? = null
    private var cachedPlainTarget: PoseTarget? = null
    private var cachedPlainRevision: Int = Int.MIN_VALUE

    init {
        pipeline.register(animator, animator.asContributor(PosePriorities.ANIMATOR))
        pipeline.register(
            scenePlayer,
            poseContributor(
                priority = PosePriorities.SCENE_POSE,
                isActive = { activeRoot != null },
                keepsPoseLive = { scenePlayer.isActive },
            ) { target, context ->
                val root = activeRoot ?: return@poseContributor
                scenePlayer.apply(root, target, context.animations)
            },
        )
        pipeline.register(
            AUTHORED_CONSTRAINTS_KEY,
            poseContributor(
                priority = PosePriorities.CONSTRAINT + 1,
                isActive = { activeInstance != null },
                keepsPoseLive = { false },
            ) { _, _ ->
                activeInstance?.applyAuthoredConstraints()
            },
        )
        pipeline.register(
            IK_CONSTRAINTS_KEY,
            poseContributor(
                priority = PosePriorities.IK,
                isActive = { activeInstance != null },
                keepsPoseLive = { activeInstance?.let { activeModel?.hasActiveIk(it) } == true },
            ) { _, context ->
                val instance = activeInstance ?: return@poseContributor
                val model = activeModel
                if (model != null) model.applyRigConstraints(instance, context)
                else applyRigConstraintsToPose(instance.poseNodes, context)
            },
        )
    }

    private var settled = false
    private var settledSceneRevision = 0
    private var settledParentRevision = 0
    private var settledPipelineRevision = Int.MIN_VALUE

    internal var posedFrame: Long = Long.MIN_VALUE
        private set

    internal var posedTick: Long = Long.MIN_VALUE

    internal var posePeriod: Long = Long.MIN_VALUE

    val hasPose: Boolean get() = posedFrame != Long.MIN_VALUE || posedTick != Long.MIN_VALUE

    internal class PendingPose(
        val driver: NodePoseDriver,
        val root: SceneObject,
        val instance: ModelSceneInstance?,
        val model: ScenePoseModel?,
        val poseTarget: PoseTarget,
        val context: AnimatorEvaluationContext,
        val parentRevision: Int,
    )

    /** Standalone single-node update convenience (for isolated previews and tests). */
    fun update(
        root: SceneObject,
        context: AnimatorEvaluationContext,
        frame: Long = Long.MIN_VALUE,
        model: ScenePoseModel? = root.scene.poseEngineOrNull?.modelOf(root),
        force: Boolean = frame == Long.MIN_VALUE,
        updateRenderFrame: Boolean = frame != Long.MIN_VALUE,
    ) {
        if (root.isRemoved || root.scene.isClosed) return
        if (updateRenderFrame && !force && posedFrame == frame) return
        SceneConstraintSolver.clearAppliedBeforeAnimation(root.scene)
        val pending = prepareAndReset(root, context, frame, model, force, updateRenderFrame) ?: return
        evaluatePreConstraint(pending)
        if (SceneConstraintSolver.needsEvaluation(root)) {
            SceneConstraintSolver.evaluateScene(
                scene = root.scene,
                poseTarget = pending.poseTarget,
            )
        }
        finishPostConstraint(pending)
    }

    internal fun prepareAndReset(
        root: SceneObject,
        context: AnimatorEvaluationContext,
        frame: Long,
        model: ScenePoseModel?,
        force: Boolean,
        updateRenderFrame: Boolean,
        hasLiveEffects: Boolean = false,
    ): PendingPose? {
        if (root.isRemoved || root.scene.isClosed) return null
        if (updateRenderFrame) {
            if (!force && posedFrame == frame) return null
            posedFrame = frame
        }

        val parentRevision = parentWorldVersion(root)
        if (!hasLiveEffects && isSettled(root, model)) {
            if (settledSceneRevision != root.branchRevision || settledParentRevision != parentRevision) {
                model?.onSettledTransformChanged()
                settledSceneRevision = root.branchRevision
                settledParentRevision = parentRevision
            }
            return null
        }

        activeRoot = root
        activeModel = model
        val instance = model?.takeIf { it.isMounted }?.prepareInstance()
        activeInstance = instance
        val poseTarget = if (instance != null) {
            instance.resetPose()
            instance.poseTarget()
        } else {
            plainTargetFor(root).also(PoseTarget::resetPose)
        }

        pipeline.prepare(poseTarget, context)
        return PendingPose(
            driver = this,
            root = root,
            instance = instance,
            model = model,
            poseTarget = poseTarget,
            context = context,
            parentRevision = parentRevision,
        )
    }

    internal fun evaluatePreConstraint(pending: PendingPose) {
        activeRoot = pending.root
        activeInstance = pending.instance
        activeModel = pending.model
        pipeline.evaluateRange(
            target = pending.poseTarget,
            context = pending.context,
            maxPriority = PosePriorities.CONSTRAINT - 1,
        )
    }

    internal fun finishPostConstraint(pending: PendingPose, hasLiveEffects: Boolean = false) {
        activeRoot = pending.root
        activeInstance = pending.instance
        activeModel = pending.model
        pipeline.evaluateRange(
            target = pending.poseTarget,
            context = pending.context,
            minPriority = PosePriorities.CONSTRAINT,
        )
        pending.model?.onPosed()

        settled = pipeline.isEmpty && !hasLiveEffects && !SceneConstraintSolver.needsEvaluation(pending.root)
        settledSceneRevision = pending.root.branchRevision
        settledParentRevision = pending.parentRevision
        settledPipelineRevision = pipeline.revision
    }

    fun reset() {
        scenePlayer.clear()
        pipeline.resetTiming()
        cachedPlainTarget?.resetPose()
        cachedPlainTarget = null
        cachedPlainRevision = Int.MIN_VALUE
        activeRoot = null
        activeInstance = null
        activeModel = null
        settled = false
        settledPipelineRevision = Int.MIN_VALUE
        posedFrame = Long.MIN_VALUE
        posedTick = Long.MIN_VALUE
        posePeriod = Long.MIN_VALUE
    }

    private fun plainTargetFor(root: SceneObject): PoseTarget {
        val current = cachedPlainTarget
        if (current != null && cachedPlainRevision == root.branchRevision) return current
        current?.resetPose()
        return PoseTarget.forHierarchy(root).also {
            cachedPlainTarget = it
            cachedPlainRevision = root.branchRevision
        }
    }

    private fun isSettled(root: SceneObject, model: ScenePoseModel?): Boolean =
        activeRoot === root &&
            activeModel === model &&
            settled &&
            pipeline.isEmpty &&
            settledPipelineRevision == pipeline.revision &&
            (model == null || model.isSettledValid()) &&
            !SceneConstraintSolver.needsEvaluation(root)

    private fun parentWorldVersion(root: SceneObject): Int =
        (root.physicalParent?.worldVersion ?: 0) * 31 + root.localTransform.modCount

    private companion object {
        val AUTHORED_CONSTRAINTS_KEY = Any()
        val IK_CONSTRAINTS_KEY = Any()
    }
}