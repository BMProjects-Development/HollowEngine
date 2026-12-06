package ru.hollowhorizon.hollowengine.client.scene

import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.animator.*
import ru.hollowhorizon.hollowengine.client.models.internal.v2.RigGroundingState
import ru.hollowhorizon.hollowengine.client.models.internal.v2.setMeshStretchScale
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.common.animation.AnimationScenePlayer
import ru.hollowhorizon.hollowengine.common.models.IkChain
import ru.hollowhorizon.hollowengine.common.scene.SceneConstraintSolver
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
    private var activeFrame: Long = Long.MIN_VALUE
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
            CHILD_OF_CONSTRAINTS_KEY,
            poseContributor(
                priority = PosePriorities.CONSTRAINT,
                isActive = { activeRoot != null },
                keepsPoseLive = { activeRoot?.let(SceneConstraintSolver::needsEvaluation) == true },
            ) { target, _ ->
                val root = activeRoot ?: return@poseContributor
                SceneConstraintSolver.evaluateScene(root.scene, target, activeFrame)
            },
        )
        pipeline.register(
            AUTHORED_CONSTRAINTS_KEY,
            poseContributor(
                priority = PosePriorities.CONSTRAINT + 1,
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

    internal var posedTick: Long = Long.MIN_VALUE

    internal var posePeriod: Long = Long.MIN_VALUE

    internal var effectAnimation: AnimatorEvaluationContext? = null
        private set

    val hasPose: Boolean get() = posedFrame != Long.MIN_VALUE || posedTick != Long.MIN_VALUE

    /** Handle carrying a root's prepared Phase-1 state across a scene-wide constraint pass into Phase 3. */
    internal class PendingPose(
        val driver: ScenePoseDriver,
        val root: SceneObject,
        val mount: ClientModelMount?,
        val poseTarget: PoseTarget,
        val context: AnimatorEvaluationContext,
        val readsEffectAnim: Boolean,
        val parentRevision: Int,
    )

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
        if (root.isRemoved || root.scene.isClosed || posedFrame == frame) return
        SceneConstraintSolver.clearAppliedBeforeAnimation(root.scene)
        val pending = beginPreConstraint(root, context, frame, mountOverride) ?: return
        if (SceneConstraintSolver.needsEvaluation(root)) {
            SceneConstraintSolver.evaluateScene(
                scene = root.scene,
                poseTarget = pending.poseTarget,
                frameToken = frame,
            )
        }
        finishPostConstraint(pending)
    }

    /**
     * Phase 1a of a phased scene pose pass: resets [root]'s transient pose and prepares its pipeline context
     * without writing animation outputs yet, so overlapping animator roots cannot wipe each other's animation.
     */
    internal fun prepareAndReset(
        root: SceneObject,
        context: AnimatorEvaluationContext,
        frame: Long = TickHandler.renderFrame,
        mountOverride: ClientModelMount? = null,
        force: Boolean = false,
        updateRenderFrame: Boolean = true,
    ): PendingPose? {
        if (root.isRemoved || root.scene.isClosed) return null
        if (updateRenderFrame) {
            if (!force && posedFrame == frame) return null
            posedFrame = frame
        }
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
            return null
        }

        activeRoot = root
        activeMount = mount
        activeFrame = frame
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

        pipeline.prepare(poseTarget, context)
        return PendingPose(
            driver = this,
            root = root,
            mount = mount,
            poseTarget = poseTarget,
            context = context,
            readsEffectAnim = readsEffectAnim,
            parentRevision = parentRevision,
        )
    }

    /**
     * Phase 1b of a phased scene pose pass: evaluates all pre-constraint stages (`< PosePriorities.CONSTRAINT`:
     * animator, extra layers, montage/scene overrides, procedural) after every participating root has been reset.
     */
    internal fun evaluatePreConstraint(pending: PendingPose) {
        activeRoot = pending.root
        activeMount = pending.mount
        pipeline.evaluateRange(
            target = pending.poseTarget,
            context = pending.context,
            maxPriority = PosePriorities.CONSTRAINT - 1,
        )
    }

    /** Combined Phase 1 helper for single-root callers. */
    internal fun beginPreConstraint(
        root: SceneObject,
        context: AnimatorEvaluationContext,
        frame: Long = TickHandler.renderFrame,
        mountOverride: ClientModelMount? = null,
        force: Boolean = false,
        updateRenderFrame: Boolean = true,
    ): PendingPose? = prepareAndReset(root, context, frame, mountOverride, force, updateRenderFrame)?.also {
        evaluatePreConstraint(it)
    }

    /**
     * Phase 3 of a phased scene pose pass: evaluates post-constraint stages (`>= PosePriorities.CONSTRAINT`
     * excluding the already-solved scene-wide [CHILD_OF_CONSTRAINTS_KEY]: authored rig constraints, IK, physics),
     * marks [mount] posed, and updates settled tracking.
     */
    internal fun finishPostConstraint(pending: PendingPose) {
        activeRoot = pending.root
        activeMount = pending.mount
        pipeline.evaluateRange(
            target = pending.poseTarget,
            context = pending.context,
            minPriority = PosePriorities.CONSTRAINT,
            skipKey = CHILD_OF_CONSTRAINTS_KEY,
        )
        if (pending.readsEffectAnim) effectAnimation = pending.context
        pending.mount?.markPosed()

        val hasEffects = pending.root.scene.vfxEffects?.hasDraws == true
        val still = pipeline.isEmpty && !hasEffects
        settled = still
        settledModel = pending.mount?.model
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
        activeMount = null
        activeFrame = Long.MIN_VALUE
        settled = false
        settledModel = null
        settledPipelineRevision = Int.MIN_VALUE
        posedFrame = Long.MIN_VALUE
        posedTick = Long.MIN_VALUE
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
        val CHILD_OF_CONSTRAINTS_KEY = Any()
        val AUTHORED_CONSTRAINTS_KEY = Any()
        val IK_CONSTRAINTS_KEY = Any()
    }
}

/** One root participating in a scene-wide phased pose pass. */
internal data class ScenePoseRequest(
    val root: SceneObject,
    val driver: ScenePoseDriver,
    val context: AnimatorEvaluationContext,
    val mount: ClientModelMount? = null,
    val force: Boolean = false,
    val updateRenderFrame: Boolean = true,
)

/**
 * Evaluates all participating mounted models and standalone scene animators in one scene in deterministic phases:
 * 0) restore prior-frame [ChildOfConstraint] transient poses before animation resets,
 * 1) animator + montage/scene overrides for every root,
 * 2) one scene-wide [SceneConstraintSolver.evaluateScene] pass (including plain siblings),
 * 3) authored model constraints + IK + physics + [ClientModelMount.markPosed] for every root.
 */
internal object ScenePosePhaser {
    fun poseScene(
        sceneRoot: SceneObject,
        requests: List<ScenePoseRequest>,
        frame: Long,
        evaluatePlainSceneWhenEmpty: Boolean = true,
    ) {
        if (sceneRoot.isRemoved || sceneRoot.scene.isClosed) return
        val hasWork = requests.any { req ->
            !req.root.isRemoved && !req.root.scene.isClosed && (req.force || !req.updateRenderFrame || req.driver.posedFrame != frame)
        }
        if (hasWork) {
            SceneConstraintSolver.clearAppliedBeforeAnimation(sceneRoot.scene)
        }

        val pending = ArrayList<ScenePoseDriver.PendingPose>(requests.size)
        val touchedByAnimation = Collections.newSetFromMap(IdentityHashMap<SceneObject, Boolean>())
        val visitedDrivers = Collections.newSetFromMap(IdentityHashMap<ScenePoseDriver, Boolean>())

        for (request in requests) {
            if (!visitedDrivers.add(request.driver)) continue
            val handle = request.driver.prepareAndReset(
                root = request.root,
                context = request.context,
                frame = frame,
                mountOverride = request.mount,
                force = request.force,
                updateRenderFrame = request.updateRenderFrame,
            ) ?: continue
            pending += handle
            touchedByAnimation.addAll(handle.poseTarget.poseNodesByIndex.values)
        }

        for (handle in pending) {
            handle.driver.evaluatePreConstraint(handle)
        }

        val shouldSolveConstraints =
            (pending.isNotEmpty() || (requests.isEmpty() && evaluatePlainSceneWhenEmpty)) &&
                SceneConstraintSolver.needsEvaluation(sceneRoot)
        if (shouldSolveConstraints) {
            SceneConstraintSolver.evaluateScene(
                scene = sceneRoot.scene,
                frameToken = frame,
                touchedNodes = touchedByAnimation,
            )
        }

        for (handle in pending) {
            handle.driver.finishPostConstraint(handle)
        }
    }
}
