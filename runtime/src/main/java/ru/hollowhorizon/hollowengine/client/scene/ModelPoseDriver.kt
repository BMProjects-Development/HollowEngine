package ru.hollowhorizon.hollowengine.client.scene

import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.ModelAnimator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePipeline
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePriorities
import ru.hollowhorizon.hollowengine.client.models.internal.animator.poseContributor
import ru.hollowhorizon.hollowengine.client.models.internal.v2.RigGroundingState
import ru.hollowhorizon.hollowengine.client.models.internal.v2.setMeshStretchScale
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel

/**
 * Drives animation, montages, and IK constraints on a mounted [ClientModelMount].
 *
 * Shared by [ClientModelAnimator] (native `AnimatorComponent`), IDE previews (`UiModel`), and the
 * legacy `Entity` animation path in `RenderManager`. Models without animation do not need a driver.
 */
internal class ModelPoseDriver(
    val animator: ModelAnimator = ModelAnimator(),
    val pipeline: PosePipeline = PosePipeline(),
) {
    private val grounding = RigGroundingState()
    private val montagePlayer = MontageScenePlayer()
    private var activeMount: ClientModelMount? = null

    init {
        pipeline.register(animator, animator.asContributor(PosePriorities.ANIMATOR))
        pipeline.register(
            montagePlayer,
            poseContributor(
                priority = PosePriorities.MONTAGE + 1,
                isActive = { activeMount != null },
                keepsPoseLive = { montagePlayer.isActive },
            ) { target, context ->
                val mount = activeMount ?: return@poseContributor
                montagePlayer.apply(mount.sceneRoot, target, context.montages)
            },
        )
        pipeline.register(
            AUTHORED_CONSTRAINTS_KEY,
            poseContributor(
                priority = PosePriorities.CONSTRAINT,
                isActive = { activeMount != null },
                keepsPoseLive = { false },
            ) { _, _ ->
                activeMount?.sceneInstance?.applyAuthoredConstraints()
            },
        )
        pipeline.register(
            IK_CONSTRAINTS_KEY,
            poseContributor(
                priority = PosePriorities.IK,
                isActive = { activeMount != null },
                keepsPoseLive = { activeMount?.let(::hasNativeIkChains) == true },
            ) { _, context ->
                activeMount?.sceneInstance?.applyRigConstraints(context, grounding, ::scaleNodeMeshes)
            },
        )
    }

    private var settled = false
    private var settledModel: AssetModel? = null
    private var settledSceneRevision = 0
    private var settledParentRevision = 0
    private var settledPipelineRevision = Int.MIN_VALUE

    internal var posedFrame: Long = Long.MIN_VALUE
        private set

    internal var posePeriod: Long = Long.MIN_VALUE

    internal var effectAnimation: AnimatorEvaluationContext? = null
        private set

    val hasPose: Boolean get() = posedFrame != Long.MIN_VALUE

    /** Advances animation, montages, and IK constraints for [mount] once per [frame]. */
    fun update(mount: ClientModelMount, context: AnimatorEvaluationContext, frame: Long = TickHandler.renderFrame) {
        if (!mount.isMounted) return
        if (posedFrame == frame) return
        posedFrame = frame
        effectAnimation = null

        val root = mount.sceneRoot
        val readsEffectAnim = root.scene.vfxEffects?.needsAnimationVariables == true
        val parentRevision = parentWorldVersion(root)

        if (isSettled(mount)) {
            if (settledSceneRevision != root.branchRevision || settledParentRevision != parentRevision) {
                mount.sceneInstance.invalidateConstraints()
                mount.sceneInstance.applyAuthoredConstraints()
                mount.markPosed()
                settledSceneRevision = root.branchRevision
                settledParentRevision = parentRevision
            }
            if (readsEffectAnim) effectAnimation = context
            return
        }

        mount.ensureReady()
        mount.sceneRoot.ensureModelsReady()
        for (node in mount.scenePoseNodes.values) node.setMeshStretchScale(null)
        mount.sceneInstance.resetPose()

        activeMount = mount
        val poseTarget = mount.poseTarget()
        pipeline.evaluate(poseTarget, context)
        if (readsEffectAnim) effectAnimation = context
        mount.markPosed()

        val hasEffects = mount.sceneRoot.scene.vfxEffects?.hasDraws == true
        val still = pipeline.isEmpty && !hasEffects
        settled = still
        settledModel = mount.model
        settledSceneRevision = root.branchRevision
        settledParentRevision = parentRevision
        settledPipelineRevision = pipeline.revision
    }

    fun reset() {
        montagePlayer.clear()
        pipeline.resetTiming()
        activeMount = null
        settled = false
        settledModel = null
        settledPipelineRevision = Int.MIN_VALUE
        posedFrame = Long.MIN_VALUE
        posePeriod = Long.MIN_VALUE
        effectAnimation = null
    }

    private fun isSettled(mount: ClientModelMount): Boolean =
        activeMount === mount &&
            settled &&
            pipeline.isEmpty &&
            settledPipelineRevision == pipeline.revision &&
            settledModel === mount.flow.value

    private fun hasNativeIkChains(mount: ClientModelMount): Boolean = mount.scenePoseNodes.values.any { node ->
        node.isActive && node.components.any { (id, c) -> c is IkChain && node.componentEnabled(id) }
    }

    private fun parentWorldVersion(root: SceneObject): Int =
        (root.physicalParent?.worldVersion ?: 0) * 31 + root.localTransform.modCount

    private fun scaleNodeMeshes(pose: SceneObject, scale: Vec3f) {
        pose.setMeshStretchScale(scale)
    }

    private companion object {
        val AUTHORED_CONSTRAINTS_KEY = Any()
        val IK_CONSTRAINTS_KEY = Any()
    }
}
