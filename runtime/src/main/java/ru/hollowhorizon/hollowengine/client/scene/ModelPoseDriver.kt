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
    private val shownBones = LinkedHashMap<SceneObject, Boolean>()

    private var baseRig: ModelRig = ModelRig.EMPTY
    private var instanceRig: ModelRig? = null
    private var assetRig: ModelRig? = null
    private var montageKey: List<Any> = emptyList()
    private var pendingRig: ModelRig? = null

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
        montageKey = emptyList()
        pendingRig = null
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

        pendingRig?.let { next ->
            pendingRig = null
            mount.rig = next
        }

        mount.ensureReady()
        mount.sceneRoot.ensureModelsReady()
        for (node in mount.scenePoseNodes.values) node.setMeshStretchScale(null)
        mount.sceneInstance.resetPose()

        pipeline.evaluate(mount.poseTarget(), context)
        layMontages(mount, context)
        if (readsEffectAnim) effectAnimation = context
        mount.sceneInstance.applyRigPose(mount.rig)
        mount.sceneInstance.applyRigConstraints(mount.rig, context, grounding, ::scaleNodeMeshes)
        mount.sceneInstance.applyAuthoredConstraints()
        mount.markPosed()

        val hasEffects = clientContext?.vfx?.hasDraws == true
        val still = pipeline.isEmpty && !hasEffects && mount.rig.ikChains().isEmpty() && !hasNativeIkChains(mount)
        settledRig = if (still) mount.rig else null
        settledModel = mount.model
        settledSceneRevision = root.branchRevision
        settledParentRevision = parentRevision
        settledPipelineRevision = pipeline.revision
    }

    fun reset() {
        shownBones.clear()
        pipeline.resetTiming()
        montageKey = emptyList()
        pendingRig = null
        settledRig = null
        settledModel = null
        settledPipelineRevision = Int.MIN_VALUE
        posedFrame = Long.MIN_VALUE
        posePeriod = Long.MIN_VALUE
        effectAnimation = null
    }

    private fun isSettled(mount: ClientModelMount): Boolean =
        settledRig != null &&
            pendingRig == null &&
            pipeline.isEmpty &&
            settledPipelineRevision == pipeline.revision &&
            settledRig === mount.rig &&
            settledModel === mount.flow.value

    private fun hasNativeIkChains(mount: ClientModelMount): Boolean = mount.scenePoseNodes.values.any { node ->
        node.isActive && node.components.any { (id, c) -> c is IkChain && node.componentEnabled(id) }
    }

    private fun layMontages(mount: ClientModelMount, context: AnimatorEvaluationContext) {
        showBones(mount, context)
        if (context.montages.isEmpty() && montageKey.isEmpty()) return
        val base = if (instanceRig != null || assetRig != null) baseRig else mount.rig
        val laid = base.withMontages(context.montages)
        if (laid.key == montageKey) mount.rig = laid.rig else pendingRig = laid.rig
        montageKey = laid.key
    }

    private fun showBones(mount: ClientModelMount, context: AnimatorEvaluationContext) {
        if (context.montages.isEmpty() && shownBones.isEmpty()) return
        val keyed = HashMap<SceneObject, Boolean>()
        val target = mount.poseTarget()
        context.montages.forEach { moment ->
            moment.montage.bones.forEach { track ->
                if (track.property != MontageBoneProperty.VISIBLE) return@forEach
                val node = target.node(track.bone) ?: return@forEach
                keyed[node] = track.valueAt(moment.time).x >= 0.5f
            }
        }
        shownBones.keys.filter { it !in keyed }.forEach { node ->
            val previous = shownBones.remove(node)
            if (previous != null && !node.isRemoved) node.setModelVisibility(previous)
        }
        keyed.forEach { (node, visible) ->
            shownBones.getOrPut(node) { node.modelVisible }
            if (node.modelVisible != visible) node.setModelVisibility(visible)
        }
    }

    private fun parentWorldVersion(root: SceneObject): Int =
        (root.physicalParent?.worldVersion ?: 0) * 31 + root.localTransform.modCount

    private fun scaleNodeMeshes(pose: SceneObject, scale: Vec3f) {
        pose.setMeshStretchScale(scale)
    }
}
