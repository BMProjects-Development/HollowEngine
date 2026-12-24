package ru.hollowhorizon.hollowengine.common.scene.pose

import ru.hollowhorizon.hollowengine.client.models.internal.ModelSceneInstance
import ru.hollowhorizon.hollowengine.client.sounds.AnimationAudioPlayer
import ru.hollowhorizon.hollowengine.common.utils.isPhysicalClient
import ru.hollowhorizon.hollowengine.client.models.internal.animator.*
import ru.hollowhorizon.hollowengine.client.models.internal.v2.applyRigConstraintsToPose
import ru.hollowhorizon.hollowengine.common.animation.AnimationScenePlayer
import ru.hollowhorizon.hollowengine.common.events.factory.EventSubscription
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneChangedEvent
import ru.hollowhorizon.hollowengine.common.scene.SceneConstraintSolver
import ru.hollowhorizon.hollowengine.common.scene.SceneFailures
import ru.hollowhorizon.hollowengine.common.scene.SceneObject

/**
 * Per-target-node pose driver owned by [ScenePoseEngine] (or created standalone for isolated model previews/tests).
 *
 * Drives base animation, registered extra layers/montage contributors, `.anim` scene effects (`scenePlayer`),
 * `ChildOf` constraints, authored rig constraints, and IK via [PosePipeline], mutating [SceneObject.localTransform]
 * directly.
 */
internal class NodePoseDriver(
    val animator: ModelAnimator = ModelAnimator(),
    val pipeline: PosePipeline = PosePipeline(),
) {
    private val scenePlayer = AnimationScenePlayer()
    private var audio: MutableMap<Any, AnimationAudioPlayer>? = null
    private var activeRoot: SceneObject? = null
    private var activeInstance: ModelSceneInstance? = null
    private var activeModel: ScenePoseModel? = null
    private var cachedPlainTarget: PoseTarget? = null
    internal val activeTarget get() = activeInstance?.poseTarget() ?: cachedPlainTarget
    private var watchedScene: Scene? = null
    private var hierarchySubscription: EventSubscription? = null
    private var wasPosed: Boolean = false

    init {
        pipeline.register(animator, poseContributor(PosePriorities.ANIMATOR, keepsPoseLive = { !animator.isEmpty }) { target, context ->
            val sample = context.sceneSample
            if (sample == null) animator.applyTo(target, context, prepareContext = false)
            else if (activeRoot === sample.root) sample.apply(target, context)
        })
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
            SceneConstraintSolver.asContributor { activeRoot?.scene },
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
        val pending = prepareAndReset(root, context, frame, model, force, updateRenderFrame) ?: return
        pipeline.evaluateRange(pending.poseTarget, pending.context)
        completePose(pending, hasLiveEffects = false)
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

        watchHierarchy(root.scene)
        activeRoot = root
        activeModel = model
        val instance = model?.takeIf { it.isMounted }?.prepareInstance()
        activeInstance = instance

        val hasWork = context.sceneSample != null || !pipeline.isEmpty || hasLiveEffects
        if (!hasWork && !wasPosed && (model == null || model.isSettledValid())) {
            return null
        }

        val poseTarget = if (instance != null) {
            instance.resetPose()
            instance.poseTarget()
        } else {
            plainTargetFor(root).also(PoseTarget::resetPose)
        }

        if (!hasWork) {
            if (isPhysicalClient) releaseAudio()
            wasPosed = false
            model?.onPosed()
            return null
        }

        pipeline.prepare(poseTarget, context)
        return PendingPose(
            driver = this,
            root = root,
            instance = instance,
            model = model,
            poseTarget = poseTarget,
            context = context,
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
            minPriority = PosePriorities.CONSTRAINT + 1,
        )
        completePose(pending, hasLiveEffects)
    }

    private fun completePose(pending: PendingPose, hasLiveEffects: Boolean) {
        pending.model?.onPosed()
        if (isPhysicalClient && pending.context.entity?.level()?.isClientSide == true &&
            pending.context.sceneSample == null) updateAudio(pending)
        wasPosed = pending.context.sceneSample != null || !pipeline.isEmpty || hasLiveEffects
    }

    private fun updateAudio(pending: PendingPose) {
        val frames = pending.context.animations
        if (audio == null && frames.none { it.audioSource != null }) return
        val playing = audio ?: mutableMapOf<Any, AnimationAudioPlayer>().also { audio = it }
        playing.entries.removeIf { (key, voice) ->
            if (frames.any { it.audioSource == key }) false else {
                voice.close()
                true
            }
        }
        for (frame in frames) {
            val key = frame.audioSource ?: continue
            playing.getOrPut(key) { AnimationAudioPlayer() }.update(
                pending.root, frame.animation, frame.time, frame.audioSpeed != 0f,
                frame.audioSpeed, frame.audioWeight, seek = frame.audioSeek, loops = frame.audioLoops,
            )
        }
    }

    private fun releaseAudio() {
        audio?.values?.forEach { it.close() }
        audio = null
    }

    fun reset() {
        if (isPhysicalClient) releaseAudio()
        val failures = SceneFailures()
        val plainTarget = cachedPlainTarget
        failures.capture { scenePlayer.clear() }
        pipeline.resetTiming()
        failures.capture { activeInstance?.resetPose() ?: plainTarget?.resetPose() }
        cachedPlainTarget = null
        unwatchHierarchy()
        activeRoot = null
        activeInstance = null
        activeModel = null
        wasPosed = false
        posedFrame = Long.MIN_VALUE
        posedTick = Long.MIN_VALUE
        posePeriod = Long.MIN_VALUE
        failures.throwIfAny()
    }

    private fun plainTargetFor(root: SceneObject): PoseTarget {
        cachedPlainTarget?.takeUnless { it.hierarchyChanged }?.let { return it }
        return PoseTarget.forHierarchy(root).also {
            it.inheritPose(cachedPlainTarget)
            cachedPlainTarget = it
        }
    }

    private fun watchHierarchy(scene: Scene) {
        if (watchedScene === scene) return
        unwatchHierarchy()
        watchedScene = scene
        hierarchySubscription = scene.onChanged.register { event ->
            if (event is SceneChangedEvent.Hierarchy) {
                cachedPlainTarget?.hierarchyChanged = true
            }
        }
    }

    private fun unwatchHierarchy() {
        hierarchySubscription?.close()
        hierarchySubscription = null
        watchedScene = null
    }

    private companion object {
        val CHILD_OF_CONSTRAINTS_KEY = Any()
        val AUTHORED_CONSTRAINTS_KEY = Any()
        val IK_CONSTRAINTS_KEY = Any()
    }
}
