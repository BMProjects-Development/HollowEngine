package ru.hollowhorizon.hollowengine.client.scene

import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.animator.*
import ru.hollowhorizon.hollowengine.client.models.internal.v2.RigGroundingState
import ru.hollowhorizon.hollowengine.client.models.internal.v2.setMeshStretchScale
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.common.animation.AnimationScenePlayer
import ru.hollowhorizon.hollowengine.common.models.IkChain
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.extension
import ru.hollowhorizon.hollowengine.common.scene.extensionOrNull
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.*
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel

/** Per-scene registry of [ScenePoseDriver]s keyed by target [SceneObject] (with or without a model mount). */
internal class ScenePoseDrivers : AutoCloseable {
    private val drivers = IdentityHashMap<SceneObject, ScenePoseDriver>()

    fun driverOf(node: SceneObject): ScenePoseDriver = drivers.getOrPut(node) { ScenePoseDriver() }

    fun driverOrNull(node: SceneObject): ScenePoseDriver? = drivers[node]

    fun remove(node: SceneObject) {
        drivers.remove(node)?.reset()
    }

    override fun close() {
        drivers.values.forEach(ScenePoseDriver::reset)
        drivers.clear()
    }
}

internal fun SceneObject.poseDriver(): ScenePoseDriver = scene.extension(::ScenePoseDrivers).driverOf(this)

internal fun SceneObject.poseDriverOrNull(): ScenePoseDriver? =
    scene.extensionOrNull<ScenePoseDrivers>()?.driverOrNull(this)

internal fun SceneObject.posePipeline(): PosePipeline = poseDriver().pipeline

/**
 * Drives animation layers, `.anim` scene effects (`ComponentFields` / `sceneOps`), and optional model
 * constraints/IK directly on any [SceneObject] hierarchy.
 */
internal class ScenePoseDriver(
    val animator: ModelAnimator = ModelAnimator(),
    val pipeline: PosePipeline = PosePipeline(),
) {
    private val grounding = RigGroundingState()
    private val scenePlayer = AnimationScenePlayer()
    private var activeRoot: SceneObject? = null
    private var activeMount: ClientModelMount? = null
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

    /** Convenience entry point for a mounted model root. */
    fun update(mount: ClientModelMount, context: AnimatorEvaluationContext, frame: Long = TickHandler.renderFrame) {
        if (!mount.isMounted) return
        update(mount.sceneRoot, context, frame, mountOverride = mount)
    }

    /** Advances animation, scene effects, and optional model constraints/IK for [root] once per [frame]. */
    fun update(
        root: SceneObject,
        context: AnimatorEvaluationContext,
        frame: Long = TickHandler.renderFrame,
        mountOverride: ClientModelMount? = null,
    ) {
        if (root.isRemoved || root.scene.isClosed) return
        if (posedFrame == frame) return
        posedFrame = frame
        effectAnimation = null

        val mount = (mountOverride ?: ClientModelMount.ofRoot(root))?.takeIf { it.isMounted }
        val readsEffectAnim = root.scene.vfxEffects?.needsAnimationVariables == true
        val parentRevision = parentWorldVersion(root)

        if (isSettled(root, mount)) {
            if (settledSceneRevision != root.branchRevision || settledParentRevision != parentRevision) {
                if (mount != null) {
                    mount.sceneInstance.invalidateConstraints()
                    mount.sceneInstance.applyAuthoredConstraints()
                    mount.markPosed()
                }
                settledSceneRevision = root.branchRevision
                settledParentRevision = parentRevision
            }
            if (readsEffectAnim) effectAnimation = context
            return
        }

        activeRoot = root
        activeMount = mount
        val poseTarget = if (mount != null) {
            mount.ensureReady()
            root.ensureModelsReady()
            for (node in mount.scenePoseNodes.values) node.setMeshStretchScale(null)
            mount.sceneInstance.resetPose()
            mount.poseTarget()
        } else {
            val target = plainTargetFor(root)
            target.resetPose()
            target
        }

        pipeline.evaluate(poseTarget, context)
        if (readsEffectAnim) effectAnimation = context
        mount?.markPosed()

        val hasEffects = root.scene.vfxEffects?.hasDraws == true
        val still = pipeline.isEmpty && !hasEffects
        settled = still
        settledModel = mount?.model
        settledSceneRevision = root.branchRevision
        settledParentRevision = parentRevision
        settledPipelineRevision = pipeline.revision
    }

    fun reset() {
        scenePlayer.clear()
        pipeline.resetTiming()
        cachedPlainTarget?.resetPose()
        cachedPlainTarget = null
        cachedPlainRevision = Int.MIN_VALUE
        activeRoot = null
        activeMount = null
        settled = false
        settledModel = null
        settledPipelineRevision = Int.MIN_VALUE
        posedFrame = Long.MIN_VALUE
        posePeriod = Long.MIN_VALUE
        effectAnimation = null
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

    private fun isSettled(root: SceneObject, mount: ClientModelMount?): Boolean =
        activeRoot === root && activeMount === mount && settled && pipeline.isEmpty && settledPipelineRevision == pipeline.revision && (mount == null || settledModel === mount.flow.value)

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
