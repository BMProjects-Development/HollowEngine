package ru.hollowhorizon.hollowengine.common.scene.pose

import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePipeline
import ru.hollowhorizon.hollowengine.common.animation.DriverGraph
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.*

/**
 * Scene-level pose engine shared by client and server.
 *
 * Every mounted model ([ScenePoseModel]) and active animator ([ScenePoseAnimator]) registers itself here through its
 * component lifecycle (`activate`/`suspend`/`remove`), eliminating per-frame tree discovery across rendering,
 * colliders, VFX, and editors. One [evaluate] call runs the full pose pipeline across the entire [Scene],
 * mutating [SceneObject.localTransform] directly so [SceneObject.worldTransform] updates lazily.
 */
internal class ScenePoseEngine : AutoCloseable {
    private val models = LinkedHashMap<SceneObject, ScenePoseModel>()
    private val animators = LinkedHashSet<ScenePoseAnimator>()
    private val drivers = IdentityHashMap<SceneObject, NodePoseDriver>()
    private val boundRoots = linkedMapOf<SceneObject, Int>()
    var propertyDrivers: DriverGraph? = null
        private set

    fun propertyDrivers(scene: Scene) = propertyDrivers ?: DriverGraph(scene).also { propertyDrivers = it }

    /** Plain subtrees may have no model or AnimatorComponent to put them in the frame. */
    fun retainAnimationRoot(root: SceneObject): AutoCloseable {
        boundRoots[root] = (boundRoots[root] ?: 0) + 1
        return AutoCloseable {
            val count = boundRoots[root] ?: return@AutoCloseable
            if (count == 1) boundRoots.remove(root) else boundRoots[root] = count - 1
        }
    }

    fun hasBoundAnimation(root: SceneObject? = null) =
        boundRoots.keys.any { !it.isRemoved && (root == null || it.isInBranch(root)) }

    /** Optional hook (e.g. client VFX) reporting whether active effects keep the scene from settling. */
    var hasLiveEffects: (() -> Boolean)? = null

    /** Gather only nodes written by the current pose, borrowing their rest transforms for encoding. */
    fun restPoses(): Map<SceneObject, TrsTransformF> {
        val poses = IdentityHashMap<SceneObject, TrsTransformF>()
        for (driver in drivers.values) driver.activeTarget?.collectRestPoses(poses)
        propertyDrivers?.transforms?.collectRestPoses(poses)
        return poses
    }

    fun animatedRestPose(node: SceneObject): TrsTransformF? {
        var root: SceneObject? = node
        while (root != null) {
            drivers[root]?.activeTarget?.animatedRestPose(node)?.let { return it }
            root = root.physicalParent
        }
        return propertyDrivers?.transforms?.rest(node)
    }

    /** Discard the previous rest transform without releasing unrelated animation layers or attachments. */
    fun forgetRestPose(node: SceneObject) {
        propertyDrivers?.transforms?.forget(node)
        var root: SceneObject? = node
        while (root != null) {
            drivers[root]?.activeTarget?.forgetRestPose(node)
            root = root.physicalParent
        }
    }

    fun resetDrivers() {
        drivers.values.toList().forEach(NodePoseDriver::reset)
    }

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

    /** Resets mounted descendant models below [root] back to their rest pose before applying parent layers. */
    fun resetDescendantModels(root: SceneObject) {
        if (models.isEmpty()) return
        for (model in models.values) {
            if (model.isMounted && model.root !== root && model.root.isInBranch(root)) {
                model.prepareInstance()?.resetPose()
            }
        }
    }

    /** Marks every mounted model nested below [root] as posed so cached static mesh matrices follow moving ancestors. */
    fun notifyDescendantModels(root: SceneObject) {
        if (models.isEmpty()) return
        for (model in models.values) {
            if (model.isMounted && model.root !== root && model.root.isInBranch(root)) {
                model.onPosed()
            }
        }
    }

    fun driverOf(node: SceneObject): NodePoseDriver = drivers.getOrPut(node) {
        node.onRemoval { drivers.remove(node)?.reset() }
        NodePoseDriver()
    }

    fun driverOrNull(node: SceneObject): NodePoseDriver? = drivers[node]

    val activeModels: Collection<ScenePoseModel> get() = models.values

    fun hasActiveAnimators(scopeRoot: SceneObject? = null): Boolean = hasBoundAnimation(scopeRoot) || animators.any { animator ->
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

        val batch = prepareAndRunPreConstraint(
            scene, frame, force, updateRenderFrame, scopeRoot,
            extraTargets, shouldPose, beforePose, makeContext,
        )

        if (batch == null) {
            if (SceneConstraintSolver.hasActiveConstraints(scene) && SceneConstraintSolver.evaluateScene(scene).evaluatedCount > 0) {
                notifyMountedModels()
            }
            return
        }

        val hasConstraints = SceneConstraintSolver.hasActiveConstraints(scene)
        if (hasConstraints) {
            SceneConstraintSolver.evaluateScene(scene)
        }

        finishPending(batch)

        if (hasConstraints && batch.hasActiveIk()) {
            SceneConstraintSolver.evaluateScene(scene)
            notifyMountedModels()
        }
    }

    internal fun prepareAndRunPreConstraint(
        scene: Scene,
        frame: Long,
        force: Boolean,
        updateRenderFrame: Boolean,
        scopeRoot: SceneObject? = null,
        extraTargets: List<SceneObject> = emptyList(),
        shouldPose: ((target: SceneObject, driver: NodePoseDriver, model: ScenePoseModel?) -> Boolean)? = null,
        beforePose: ((target: SceneObject, driver: NodePoseDriver, model: ScenePoseModel?) -> Unit)? = null,
        makeContext: (target: SceneObject) -> AnimatorEvaluationContext,
    ): ScenePoseBatch? {
        val properties = propertyDrivers?.prepare(scopeRoot, makeContext)
        fun finish(batch: ScenePoseBatch? = null): ScenePoseBatch? {
            properties?.finish()
            return batch
        }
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

        for (root in boundRoots.keys) {
            if (root.isRemoved || scopeRoot != null && !root.isInBranch(scopeRoot)) continue
            if (seenTargets.add(root)) targets += root
        }

        for (extra in extraTargets) {
            if (!extra.isRemoved && extra.scene === scene && seenTargets.add(extra)) {
                targets += extra
            }
        }

        if (targets.isEmpty()) return finish()

        val hasConstraints = SceneConstraintSolver.hasActiveConstraints(scene)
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

        if (candidates.isEmpty() || !anyWantsPose) return finish()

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

        return finish(ScenePoseBatch(this, pending, liveEffects))
    }

    internal fun finishPending(batch: ScenePoseBatch) {
        for (handle in batch.pending) {
            handle.driver.finishPostConstraint(handle, hasLiveEffects = batch.hasLiveEffects)
            notifyDescendantModels(handle.root)
        }
    }

    internal fun notifyMountedModels() {
        for (model in models.values) {
            if (model.isMounted) model.onPosed()
        }
    }

    override fun close() {
        resetDrivers()
        drivers.clear()
        models.clear()
        animators.clear()
        boundRoots.clear()
        propertyDrivers?.close()
        propertyDrivers = null
        hasLiveEffects = null
    }

    internal class ScenePoseBatch(
        val engine: ScenePoseEngine,
        val pending: List<NodePoseDriver.PendingPose>,
        val hasLiveEffects: Boolean,
    ) {
        fun hasActiveIk(): Boolean = pending.any { handle ->
            val instance = handle.instance ?: return@any false
            handle.model?.hasActiveIk(instance) == true
        }
    }

    private class Participant(
        val target: SceneObject,
        val driver: NodePoseDriver,
        val model: ScenePoseModel?,
        val wantsPose: Boolean,
    )

    companion object {
        /**
         * Sample every clip, then solve linked owners in dependency order. A dependent receives
         * its target's accepted placement and final bone pose, including IK.
         */
        fun evaluateAll(
            scenes: Collection<Scene>,
            frame: Long = Long.MIN_VALUE,
            force: Boolean = frame == Long.MIN_VALUE,
            updateRenderFrame: Boolean = frame != Long.MIN_VALUE,
            shouldPose: ((scene: Scene, target: SceneObject, driver: NodePoseDriver, model: ScenePoseModel?) -> Boolean)? = null,
            beforePose: ((scene: Scene, target: SceneObject, driver: NodePoseDriver, model: ScenePoseModel?) -> Unit)? = null,
            simulation: SceneSimulationStep? = null,
            sampleRoots: Map<Scene, SceneObject> = emptyMap(),
            makeContext: (scene: Scene, target: SceneObject) -> AnimatorEvaluationContext = { _, _ -> AnimatorEvaluationContext() },
        ) {
            if (scenes.isEmpty()) return
            val seenScenes = Collections.newSetFromMap(IdentityHashMap<Scene, Boolean>())
            val liveScenes = ArrayList<Scene>(scenes.size)
            for (scene in scenes) {
                if (!scene.isClosed && seenScenes.add(scene)) {
                    liveScenes += scene
                }
            }
            if (liveScenes.isEmpty()) return

            val batches = IdentityHashMap<Scene, ScenePoseBatch>(liveScenes.size)
            for (scene in liveScenes) {
                val root = sampleRoots[scene]
                val engine = if (root != null) scene.poseEngine else scene.poseEngineOrNull ?: continue
                val batch = engine.prepareAndRunPreConstraint(
                    scene = scene,
                    scopeRoot = root,
                    extraTargets = listOfNotNull(root),
                    frame = frame,
                    force = force,
                    updateRenderFrame = updateRenderFrame,
                    shouldPose = shouldPose?.let { cb ->
                        { target, driver, model ->
                            cb(
                                scene,
                                target,
                                driver,
                                model
                            )
                        }
                    },
                    beforePose = beforePose?.let { cb ->
                        { target, driver, model ->
                            cb(
                                scene,
                                target,
                                driver,
                                model
                            )
                        }
                    },
                    makeContext = { target -> makeContext(scene, target) },
                ) ?: continue
                batches[scene] = batch
            }

            fun finish(group: List<Scene>): SceneConstraintReport {
                val constraints = group.any(SceneConstraintSolver::hasActiveConstraints)
                val report = if (constraints) SceneConstraintSolver.evaluateNodes(group) else SceneConstraintReport.EMPTY
                var repeat = false
                for (scene in group) {
                    val batch = batches[scene]
                    if (batch != null) {
                        simulation?.moved(scene)?.let { accepted ->
                            val modelToWorld = TrsTransformF().setCompositionOf(
                                Vec3f(accepted.position.x.toFloat(), accepted.position.y.toFloat(), accepted.position.z.toFloat()),
                                accepted.rotation, accepted.scale,
                            )
                            for (handle in batch.pending) handle.context.modelToWorld = modelToWorld
                        }
                        batch.engine.finishPending(batch)
                        if (constraints && batch.hasActiveIk()) repeat = true
                    } else if (report.evaluatedCount > 0 && SceneConstraintSolver.hasActiveConstraints(scene)) {
                        scene.poseEngineOrNull?.notifyMountedModels()
                    }
                }
                if (!repeat) return report
                val final = SceneConstraintSolver.evaluateNodes(group)
                if (final.evaluatedCount > 0) for (scene in group) {
                    if (SceneConstraintSolver.hasActiveConstraints(scene)) scene.poseEngineOrNull?.notifyMountedModels()
                }
                return final
            }

            SceneConstraintSolver.solve(liveScenes, simulation, ::finish)
        }
    }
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
