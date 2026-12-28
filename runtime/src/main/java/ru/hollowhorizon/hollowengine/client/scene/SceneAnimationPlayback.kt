package ru.hollowhorizon.hollowengine.client.scene

import ru.hollowhorizon.hollowengine.client.sounds.AnimationAudioPlayer
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AuthoredAnimationClip
import ru.hollowhorizon.hollowengine.client.vfx.SceneVfxEffects
import ru.hollowhorizon.hollowengine.client.vfx.VfxBudget
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.AnimationBlend
import ru.hollowhorizon.hollowengine.common.animation.AnimationTransition
import ru.hollowhorizon.hollowengine.common.animation.ModelAnimations
import ru.hollowhorizon.hollowengine.common.animation.AnimationNla
import ru.hollowhorizon.hollowengine.common.animation.ClipClock
import ru.hollowhorizon.hollowengine.common.animation.NodeTrackProperty
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.SceneMotionPreview
import ru.hollowhorizon.hollowengine.common.scene.extension
import ru.hollowhorizon.hollowengine.common.scene.extensionOrNull
import ru.hollowhorizon.hollowengine.common.scene.pose.SceneAnimationSample
import ru.hollowhorizon.hollowengine.common.scene.pose.ScenePoseEngine
import ru.hollowhorizon.hollowengine.common.scene.pose.poseDriverOrNull
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSceneView
import ru.hollowhorizon.hollowengine.common.vfx.DEFAULT_MAX_STEP
import kotlin.math.abs

internal inline fun Scene.forEachSceneEffect(action: (SceneVfxEffects) -> Unit) {
    vfxEffects?.let(action)
    for (binding in activeBindings(UiSceneView::class)) {
        val view = binding.owner.component(binding.id) as? UiSceneView ?: continue
        view.extensionOrNull(SceneVfxEffects::class)?.let(action)
    }
}

internal val Scene.presentationTime get() = extensionOrNull<ClipClock>()?.seconds

/** One owner advances an isolated scene. Any number of views may draw its last frame. */
class SceneAnimationPlayback(
    val audio: AnimationAudioPlayer = AnimationAudioPlayer(preview = true),
) : AutoCloseable {
    /** Stage and actor playbacks share a final constraint pass, including the last IK solution. */
    class Batch {
        private val frames = linkedMapOf<Scene, SceneAnimationSample>()
        private val completions = mutableListOf<() -> Unit>()

        internal fun add(frame: SceneAnimationSample, finish: () -> Unit) {
            require(frames.put(frame.root.scene, frame) == null) { "Duplicate scene sample" }
            completions += finish
        }

        fun evaluate() {
            ScenePoseEngine.evaluateAll(frames.keys, sampleRoots = frames.mapValues { it.value.root }) { scene, _ ->
                frames.getValue(scene).context()
            }
            completions.forEach { it() }
            frames.clear()
            completions.clear()
        }
    }

    private val transition = AnimationTransition()

    internal var blend: AnimationBlend? = null
        private set

    fun beginTransition(clock: AnimationBlend?) {
        blend = clock
        transition.begin(clock)
    }

    private var root: SceneObject? = null
    private var source: AnimationClip? = null
    private var inputs: Map<String, Float>? = null
    private var simulatedStep = 0
    private var elapsedOffset = 0f
    private val controlled = mutableSetOf<SceneVfxEffects>()

    fun invalidate() {
        source = null
    }

    override fun close() {
        blend = null
        transition.clear()
        audio.close()
        controlled.forEach { it.releaseTimeline() }
        controlled.clear()
        val previous = root
        root = null
        source = null
        inputs = null
        if (previous != null && !previous.isRemoved && !previous.scene.isClosed) {
            (previous.scene.transformParent as? SceneMotionPreview)?.reset()
            previous.poseDriverOrNull()?.reset()
        }
        if (previous != null && !previous.scene.isClosed) previous.scene.extensionOrNull<ClipClock>()?.release(this)
    }

    /** Unrecorded edits at the playhead affect only the final pose, never the history of the simulation. */
    fun seek(
        target: SceneObject, animation: AnimationAsset, seconds: Float, data: Map<String, Float> = emptyMap(),
        displayed: AnimationAsset = animation, batch: Batch? = null, elapsed: Float = seconds,
    ) {
        val clip = source?.takeIf { it.asset === animation } ?: AuthoredAnimationClip(animation.previewTarget, animation)
        val frame = if (displayed === animation) clip else AuthoredAnimationClip(displayed.previewTarget, displayed)
        seek(target, clip, seconds, data, frame, batch, elapsed)
    }

    fun seek(
        target: SceneObject, animation: AnimationClip, seconds: Float, data: Map<String, Float> = emptyMap(),
        displayed: AnimationClip = animation, batch: Batch? = null, elapsed: Float = seconds,
    ) {
        require(seconds.isFinite())
        if (target !== root) close()
        if (target.isRemoved || target.scene.isClosed) return
        root = target
        val scene = target.scene
        if (blend?.finished == true) blend = null
        val frame = SceneAnimationSample(target, displayed, seconds, data, transition, elapsed)
        val offset = elapsed - seconds
        scene.extension(::ClipClock).sample(this, frame.seconds)
        val targetStep = (frame.seconds / DEFAULT_MAX_STEP + STEP_EPSILON).toInt()
        val reset = source !== animation || inputs !== data || targetStep < simulatedStep || abs(offset - elapsedOffset) > STEP_EPSILON
        controlled.removeAll { it.isClosed }
        if (reset) {
            simulatedStep = 0
            elapsedOffset = offset
            if (targetStep > 0) SceneAnimationSample(target, animation, 0f, data, elapsed = offset).evaluate()
            scene.forEachSceneEffect { controlled.add(it) }
            controlled.forEach { it.restart() }
        }

        val remaining = targetStep - simulatedStep
        val start = simulatedStep
        var needsSteps = false
        scene.forEachSceneEffect { if (it.hasSimulation) needsSteps = true }
        if (!needsSteps && remaining > 1) {
            needsSteps = animation.asset?.canActivateEffects(frame.client, target) == true
        }
        val count = if (needsSteps) remaining.coerceAtMost(SceneVfxEffects.MAX_SEEK_STEPS) else 0
        for (i in 1..count) {
            val next = start + (remaining.toLong() * i / count).toInt()
            val time = simulatedStep * DEFAULT_MAX_STEP
            if (!reset || i != 1) SceneAnimationSample(target, animation, time, data, elapsed = offset + time).evaluate()
            val dt = (next - simulatedStep) * DEFAULT_MAX_STEP
            scene.forEachSceneEffect { effects ->
                controlled.add(effects)
                effects.useData(data)
                effects.budget = VfxBudget.share(1)
                effects.advanceTimeline(time, dt)
            }
            simulatedStep = next
        }
        fun finish() {
            scene.forEachSceneEffect { effects ->
                val first = controlled.add(effects)
                effects.useData(data)
                effects.finishTimelineFrame(frame.seconds, first || reset || remaining > 0)
            }
            simulatedStep = targetStep
            source = animation
            inputs = data
        }
        if (batch == null) {
            frame.evaluate()
            finish()
        } else {
            batch.add(frame, ::finish)
        }
    }

    /** An empty simulation at the start of a seek may gain emitters before the destination. */
    private fun AnimationAsset.canActivateEffects(
        client: Boolean, owner: SceneObject, depth: Int = 0,
        visited: MutableMap<Pair<SceneObject, String>, Int> = mutableMapOf(),
    ): Boolean {
        if (attachments.isNotEmpty() || nodes.any { it.property == NodeTrackProperty.ENABLED } ||
            properties.any { it.property == ComponentFields.ENABLED_PROPERTY }) return true
        if (depth >= AnimationNla.MAX_NESTING_DEPTH) return false
        for (placement in clips) {
            val node = placement.resolveTargetNode(owner) ?: owner
            val id = node to placement.clip
            if ((visited[id] ?: Int.MAX_VALUE) <= depth) continue
            visited[id] = depth
            val clip = placement.boundClip ?: ModelAnimations.resolve(placement.clip, ModelAnimations.owner(node), client)
            val nested = clip?.asset ?: continue
            if (nested.canActivateEffects(client, node, depth + 1, visited)) return true
        }
        return false
    }

    private companion object {
        const val STEP_EPSILON = 0.0001f
    }
}
