package ru.hollowhorizon.hollowengine.common.animation

import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimationPose
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.Easing
import ru.hollowhorizon.hollowengine.common.utils.math.Easing.Easing as Curve

/** One playback clock drives all layers, including audio. Durations are in seconds of played time. */
class AnimationBlend(val duration: Float, val easing: Curve = Easing.linear, elapsed: Float = 0f) {
    var elapsed = 0f
        private set
    var weight = 0f
        private set
    val finished get() = elapsed >= duration

    init {
        require(duration.isFinite() && duration >= 0f)
        advance(elapsed)
    }

    companion object {
        /** A non-looping run must reach the requested final pose before releasing its owners. */
        fun forSeek(duration: Float, easing: Curve, remaining: Float, loop: Boolean): AnimationBlend? {
            require(duration.isFinite() && duration >= 0f)
            if (duration == 0f) return null
            val span = if (loop) duration else minOf(duration, remaining)
            return if (span > 0f) AnimationBlend(span, easing) else null
        }
    }

    fun advance(seconds: Float) {
        require(seconds.isFinite() && seconds >= 0f)
        elapsed = (elapsed + seconds).coerceAtMost(duration)
        weight = when {
            finished -> 1f
            elapsed == 0f -> 0f
            else -> easing.eased(elapsed / duration).also { require(it.isFinite()) }.coerceIn(0f, 1f)
        }
    }
}

/** Retain the last evaluated layer, before constraints. No second scene or outgoing clock is needed. */
class AnimationTransition {
    private var lastPose: AnimationPose? = null
    private var lastMotion = SceneMotion.NONE
    private var lastMoments: List<AnimationMoment> = emptyList()
    private var owner: SceneObject? = null
    private var source: AnimationPose? = null
    private var motion = SceneMotion.NONE
    private var properties: TransitionFields? = null
    private var blend: AnimationBlend? = null

    fun begin(clock: AnimationBlend?) {
        val root = owner
        if (root?.isRemoved == true || clock == null || clock.finished) {
            release()
            return
        }
        source = lastPose
        motion = lastMotion
        blend = clock
        properties = if (root == null) null else TransitionFields(clock).also { it.capture(root, lastMoments, properties) }
    }

    private fun release() {
        source = null
        motion = SceneMotion.NONE
        properties = null
        blend = null
    }

    fun clear() {
        release()
        lastPose = null
        owner = null
        lastMoments = emptyList()
        lastMotion = SceneMotion.NONE
    }

    internal fun motion(next: SceneMotion): SceneMotion {
        if (blend?.finished == true) release()
        val clock = blend
        lastMotion = if (clock == null) next else motion.blend(next, clock.weight, crossfade = true)
        return lastMotion
    }

    internal fun sample(root: SceneObject, pose: AnimationPose, moments: List<AnimationMoment>): AnimationPose {
        if (owner !== root && owner != null) clear()
        owner = root
        if (blend?.finished == true) release()
        lastMoments = moments
        properties?.let { fields -> moments.forEach { it.transition = fields } }
        val from = source
        val result = if (from == null) pose else AnimationPose.mix(from, pose, checkNotNull(blend).weight)
        lastPose = result
        return result
    }
}

/** Accumulate layered numeric tracks first, then write each mixed property once. */
internal class TransitionFields(private val clock: AnimationBlend) {
    private data class Key(val entry: ComponentEntry, val name: String)
    private class Value(val source: FloatArray, var target: Any? = null)
    private val values = linkedMapOf<Key, Value>()

    fun capture(root: SceneObject, moments: List<AnimationMoment>, previous: TransitionFields?) {
        fun remember(key: Key) {
            if (!key.entry.store.contains(key.entry)) return
            ComponentFields.read(key.entry.data, key.name)?.let { values[key] = Value(it) }
        }
        previous?.values?.keys?.forEach(::remember)
        for (moment in moments) {
            val scope = root.resolveRelative(moment.scopePath) ?: continue
            for (track in moment.animation.properties) {
                if (track.discrete.isNotEmpty()) continue
                val id = track.componentId ?: continue
                val owner = resolveAnimationTarget(scope, track.target) ?: continue
                val entry = owner.componentSet.entry(id) ?: continue
                remember(Key(entry, ComponentFields.fieldName(entry.data, track.property)))
            }
        }
    }

    fun accumulate(entry: ComponentEntry, name: String, current: Any, type: NumericType<*>, sample: (Any) -> Any?) {
        val value = values.getOrPut(Key(entry, name)) { Value(type.channels(current)) }
        value.target = sample(value.target ?: current)
    }

    fun apply(retain: (AnimationRestState.Field) -> Unit) {
        for ((key, value) in values) {
            val (entry, name) = key
            if (entry.owner.isRemoved || !entry.store.contains(entry)) continue
            val input = entry.data
            val target = value.target
            value.target = null
            val result = ComponentFields.transition(input, name, value.source, target, clock.weight) { index ->
                val field = AnimationRestState.Field(entry, index, name.substringAfter('.', ""))
                retain(field)
                entry.owner.scene.animationRest.initial(field)
            }
            if (result !== input) entry.store.set(entry.id, result, replicate = false)
        }
    }
}
