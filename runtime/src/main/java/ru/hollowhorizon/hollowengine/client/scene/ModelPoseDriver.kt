package ru.hollowhorizon.hollowengine.client.scene

import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.ModelAnimator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePipeline
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePriorities
import ru.hollowhorizon.hollowengine.client.models.internal.manager.RigAssets
import ru.hollowhorizon.hollowengine.client.models.internal.v2.RigGroundingState
import ru.hollowhorizon.hollowengine.client.models.internal.v2.setMeshStretchScale
import ru.hollowhorizon.hollowengine.client.vfx.vfx
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel

/**
 * Drives animation, montages, rig pose offsets, and IK constraints on a mounted [ClientModelMount].
 *
 * Shared by [ClientModelAnimator] (native `AnimatorComponent`), IDE previews (`UiModel`), and the
 * legacy `Entity` animation path in `RenderManager`. Models without animation do not need a driver.
 */
internal class ModelPoseDriver(
    val animator: ModelAnimator = ModelAnimator(),
    val pipeline: PosePipeline = PosePipeline(),
) {
    init {
        pipeline.register(animator, animator.asContributor(PosePriorities.ANIMATOR))
    }

    private val grounding = RigGroundingState()
    private val montagePlayer = MontageScenePlayer()

    private var baseRig: ModelRig = ModelRig.EMPTY
    private var instanceRig: ModelRig? = null
    private var assetRig: ModelRig? = null

    private var settledRig: ModelRig? = null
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

    /** Applies an overlay rig (e.g. legacy entity `.rig` overrides) onto [mount]. */
    fun syncOverlayRig(mount: ClientModelMount, overlay: ModelRig) {
        val asset = RigAssets.of(mount.location)
        if (overlay === instanceRig && asset === assetRig) return
        instanceRig = overlay
        assetRig = asset
        baseRig = asset.overlay(overlay)
        mount.rig = baseRig
    }

    /** Advances animation, montages, rig poses, and IK constraints for [mount] once per [frame]. */
    fun update(mount: ClientModelMount, context: AnimatorEvaluationContext, frame: Long = TickHandler.renderFrame) {
        if (!mount.isMounted) return
        if (posedFrame == frame) return
        posedFrame = frame
        effectAnimation = null

        val root = mount.sceneRoot
        val clientContext = root.scene.context as? ClientSceneContext
        val readsEffectAnim = clientContext?.vfx?.needsAnimationVariables == true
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

        val poseTarget = mount.poseTarget()
        pipeline.evaluate(poseTarget, context)
        montagePlayer.apply(root, poseTarget, context.montages)
        if (readsEffectAnim) effectAnimation = context
        mount.sceneInstance.applyRigPose(mount.rig)
        mount.sceneInstance.applyRigConstraints(mount.rig, context, grounding, ::scaleNodeMeshes)
        mount.sceneInstance.applyAuthoredConstraints()
        mount.markPosed()

        val hasEffects = clientContext?.vfx?.hasDraws == true
        val still = pipeline.isEmpty && !hasEffects && mount.rig.ikChains().isEmpty() && !hasNativeIkChains(mount) && !montagePlayer.isActive
        settledRig = if (still) mount.rig else null
        settledModel = mount.model
        settledSceneRevision = root.branchRevision
        settledParentRevision = parentRevision
        settledPipelineRevision = pipeline.revision
    }

    fun reset() {
        montagePlayer.clear()
        pipeline.resetTiming()
        settledRig = null
        settledModel = null
        settledPipelineRevision = Int.MIN_VALUE
        posedFrame = Long.MIN_VALUE
        posePeriod = Long.MIN_VALUE
        effectAnimation = null
    }

    private fun isSettled(mount: ClientModelMount): Boolean =
        settledRig != null &&
            !montagePlayer.isActive &&
            pipeline.isEmpty &&
            settledPipelineRevision == pipeline.revision &&
            settledRig === mount.rig &&
            settledModel === mount.flow.value

    private fun hasNativeIkChains(mount: ClientModelMount): Boolean = mount.scenePoseNodes.values.any { node ->
        node.isActive && node.components.any { (id, c) -> c is IkChain && node.componentEnabled(id) }
    }

    private fun parentWorldVersion(root: SceneObject): Int =
        (root.physicalParent?.worldVersion ?: 0) * 31 + root.localTransform.modCount

    private fun scaleNodeMeshes(pose: SceneObject, scale: Vec3f) {
        pose.setMeshStretchScale(scale)
    }
}
