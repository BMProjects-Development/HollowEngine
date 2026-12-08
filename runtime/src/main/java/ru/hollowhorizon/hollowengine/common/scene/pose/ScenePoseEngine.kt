package ru.hollowhorizon.hollowengine.common.scene.pose

import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePipeline
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneConstraintSolver
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.extension
import ru.hollowhorizon.hollowengine.common.scene.extensionOrNull
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Scene-level pose engine shared by client and server.
 *
 * Every mounted model ([ScenePoseModel]) and active animator ([ScenePoseAnimator]) registers itself here through its
 * component lifecycle (`activate`/`suspend`/`remove`), eliminating per-frame tree discovery across rendering,
 * colliders, VFX, and editors. One [evaluate] call runs the full pose pipeline across the entire [Scene],
 * mutating [SceneObject.localTransform] directly so [SceneObject.worldTransform] updates lazily without affecting
 * [SceneObject.persistedTransformOrNull].
 */
internal class ScenePoseEngine : AutoCloseable {
    private val models = LinkedHashMap<SceneObject, ScenePoseModel>()
    private val animators = LinkedHashSet<ScenePoseAnimator>()
    private val drivers = IdentityHashMap<SceneObject, NodePoseDriver>()

    /** Optional hook (e.g. client VFX) reporting whether active effects keep the scene from settling. */
    var hasLiveEffects: (() -> Boolean)? = null

    fun registerModel(model: ScenePoseModel) {
        models[model.root] = model
    }

    fun unregisterModel(root: SceneObject, model: ScenePoseModel) {
        if (models[root] === model) models.remove(root)
    }

    fun unregisterModel(model: ScenePoseModel) {
        unregisterModel(model.root, model)
    }

    fun registerAnimator(animator: ScenePoseAnimator) {
        animators.add(animator)
    }

    fun unregisterAnimator(animator: ScenePoseAnimator) {
        animators.remove(animator)
    }

    fun modelOf(node: SceneObject): ScenePoseModel? = models[node]?.takeIf { it.isMounted }

    /** Marks every mounted model nested below [root] as posed so cached static mesh matrices follow moving ancestors. */
    fun notifyDescendantModels(root: SceneObject) {
        if (models.size <= 1) return
        for (model in models.values) {
            if (model.isMounted && model.root !== root && model.root.isInBranch(root)) {
                model.onPosed()
            }
        }
    }

    fun driverOf(node: SceneObject): NodePoseDriver = drivers.getOrPut(node) { NodePoseDriver() }

    fun driverOrNull(node: SceneObject): NodePoseDriver? = drivers[node]

    fun removeDriver(node: SceneObject) {
        drivers.remove(node)?.reset()
    }

    val activeModels: Collection<ScenePoseModel> get() = models.values
    val activeAnimators: Collection<ScenePoseAnimator> get() = animators

    fun hasActiveAnimators(scopeRoot: SceneObject? = null): Boolean = animators.any { animator ->
        val target = animator.resolveTargetNode() ?: return@any false
        if (scopeRoot != null && !target.isInBranch(scopeRoot)) return@any false
        val driver = drivers[target] ?: return@any true
        !driver.pipeline.isEmpty
    }

    /**
     * Evaluates every registered model, animator, and [ru.hollowhorizon.hollowengine.common.scene.ChildOf] constraint
     * in [scene] (optionally scoped to [scopeRoot]).
     */
    fun evaluate(
        scene: Scene,
        frame: Long = Long.MIN_VALUE,
        force: Boolean = frame == Long.MIN_VALUE,
        updateRenderFrame: Boolean = frame != Long.MIN_VALUE,
        scopeRoot: SceneObject? = null,
        extraTargets: List<SceneObject> = emptyList(),
        shouldPose: ((target: SceneObject, driver: NodePoseDriver, model: ScenePoseModel?) -> Boolean)? = null,
        beforePose: ((target: SceneObject, driver: NodePoseDriver, model: ScenePoseModel?) -> Unit)? = null,
        makeContext: (target: SceneObject) -> AnimatorEvaluationContext,
    ) {
        if (scene.isClosed) return
        if (scopeRoot != null && scopeRoot.isRemoved) return

        val animatorDriven = Collections.newSetFromMap(IdentityHashMap<SceneObject, Boolean>())
        val targets = ArrayList<SceneObject>(models.size + animators.size + extraTargets.size)
        val seenTargets = Collections.newSetFromMap(IdentityHashMap<SceneObject, Boolean>())

        if (animators.isNotEmpty()) {
            for (animator in animators.toList()) {
                val target = animator.prepareForPose() ?: continue
                if (target.isRemoved || target.scene !== scene) continue
                if (scopeRoot != null && !target.isInBranch(scopeRoot)) continue
                animatorDriven += target
                if (seenTargets.add(target)) targets += target
            }
        }

        if (models.isNotEmpty()) {
            for (model in models.values.toList()) {
                if (!model.isMounted || model.root.isRemoved || model.root.scene !== scene) continue
                if (scopeRoot != null && !model.root.isInBranch(scopeRoot)) continue
                val driver = driverOf(model.root)
                if (model.root !in animatorDriven) {
                    model.prepareDefaultAnimator(driver)
                }
                if (seenTargets.add(model.root)) targets += model.root
            }
        }

        for (extra in extraTargets) {
            if (!extra.isRemoved && extra.scene === scene && seenTargets.add(extra)) {
                targets += extra
            }
        }

        val hasConstraints = SceneConstraintSolver.hasActiveConstraints(scene)
        if (targets.isEmpty()) {
            if (hasConstraints) SceneConstraintSolver.evaluateScene(scene)
            return
        }

        val candidates = ArrayList<Participant>(targets.size)
        var anyWantsPose = false
        for (target in targets) {
            val driver = driverOf(target)
            if (updateRenderFrame && !force && driver.posedFrame == frame) continue
            val model = models[target]?.takeIf { it.isMounted }
            val wants = shouldPose?.invoke(target, driver, model) ?: true
            if (wants) anyWantsPose = true
            candidates += Participant(target, driver, model, wants)
        }

        if (candidates.isEmpty() || !anyWantsPose) return

        val selected = if (hasConstraints) candidates else candidates.filter { it.wantsPose }
        val liveEffects = hasLiveEffects?.invoke() == true
        val pending = ArrayList<NodePoseDriver.PendingPose>(selected.size)

        for (entry in selected) {
            beforePose?.invoke(entry.target, entry.driver, entry.model)
            val handle = entry.driver.prepareAndReset(
                root = entry.target,
                context = makeContext(entry.target),
                frame = frame,
                model = entry.model,
                force = force,
                updateRenderFrame = updateRenderFrame,
                hasLiveEffects = liveEffects,
            ) ?: continue
            pending += handle
        }

        for (handle in pending) {
            handle.driver.evaluatePreConstraint(handle)
        }

        if (SceneConstraintSolver.hasActiveConstraints(scene)) {
            SceneConstraintSolver.evaluateScene(scene)
        }

        for (handle in pending) {
            handle.driver.finishPostConstraint(handle, hasLiveEffects = liveEffects)
            notifyDescendantModels(handle.root)
        }
    }

    override fun close() {
        drivers.values.forEach(NodePoseDriver::reset)
        drivers.clear()
        models.clear()
        animators.clear()
        hasLiveEffects = null
    }

    private class Participant(
        val target: SceneObject,
        val driver: NodePoseDriver,
        val model: ScenePoseModel?,
        val wantsPose: Boolean,
    )
}

internal val Scene.poseEngine: ScenePoseEngine
    get() = extension(::ScenePoseEngine)

internal val Scene.poseEngineOrNull: ScenePoseEngine?
    get() = extensionOrNull()

internal fun SceneObject.poseDriver(): NodePoseDriver = scene.poseEngine.driverOf(this)

internal fun SceneObject.poseDriverOrNull(): NodePoseDriver? = scene.poseEngineOrNull?.driverOrNull(this)

internal fun SceneObject.posePipeline(): PosePipeline = poseDriver().pipeline

/**
 * Evaluates poses for this [Scene] without allocating [ScenePoseEngine] on static scenes that carry neither models,
 * animators, nor [ru.hollowhorizon.hollowengine.common.scene.ChildOf] constraints.
 */
internal fun Scene.evaluatePoses(
    frame: Long = Long.MIN_VALUE,
    force: Boolean = frame == Long.MIN_VALUE,
    updateRenderFrame: Boolean = frame != Long.MIN_VALUE,
    scopeRoot: SceneObject? = null,
    extraTargets: List<SceneObject> = emptyList(),
    shouldPose: ((target: SceneObject, driver: NodePoseDriver, model: ScenePoseModel?) -> Boolean)? = null,
    beforePose: ((target: SceneObject, driver: NodePoseDriver, model: ScenePoseModel?) -> Unit)? = null,
    makeContext: (target: SceneObject) -> AnimatorEvaluationContext = { AnimatorEvaluationContext() },
) {
    if (isClosed) return
    val engine = poseEngineOrNull
    if (engine == null) {
        if (extraTargets.isEmpty()) {
            if (SceneConstraintSolver.hasActiveConstraints(this)) {
                SceneConstraintSolver.evaluateScene(this)
            }
            return
        }
        poseEngine.evaluate(
            scene = this,
            frame = frame,
            force = force,
            updateRenderFrame = updateRenderFrame,
            scopeRoot = scopeRoot,
            extraTargets = extraTargets,
            shouldPose = shouldPose,
            beforePose = beforePose,
            makeContext = makeContext,
        )
        return
    }
    engine.evaluate(
        scene = this,
        frame = frame,
        force = force,
        updateRenderFrame = updateRenderFrame,
        scopeRoot = scopeRoot,
        extraTargets = extraTargets,
        shouldPose = shouldPose,
        beforePose = beforePose,
        makeContext = makeContext,
    )
}
