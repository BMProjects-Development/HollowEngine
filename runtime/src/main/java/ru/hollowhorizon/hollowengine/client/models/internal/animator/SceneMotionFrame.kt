package ru.hollowhorizon.hollowengine.client.models.internal.animator

import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.SceneMotion
import ru.hollowhorizon.hollowengine.common.animation.SceneTrajectory
import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.models.LayerBlendMode
import ru.hollowhorizon.hollowengine.common.models.ClipAnimationLayerSpec

/** Shared only by the pose drivers participating in a single authoritative tick. */
internal class SceneMotionFrame {
    var motion = SceneMotion.NONE
        private set

    fun add(delta: SceneMotion, weight: Float, mode: LayerBlendMode) {
        motion = motion.blend(delta, weight, additive = mode == LayerBlendMode.Additive)
    }
}

internal class PlayedMotion(private val asset: AnimationAsset, target: PoseTarget) {
    private val trajectory = SceneTrajectory(target)
    var delta = SceneMotion.NONE
        private set

    fun span(from: Float, to: Float, mode: AnimationPlayMode = AnimationPlayMode.Once) {
        delta = delta.then(trajectory.between(asset, from, to, mode))
    }
}

internal fun AnimatorEvaluationContext.playedMotion(asset: AnimationAsset?, target: PoseTarget): PlayedMotion? =
    if (motionFrame != null && asset != null && (asset.clips.isNotEmpty() || asset.nodes.any { it.target?.isScene == true }))
        PlayedMotion(asset, target) else null

/** Section jumps consume no distance. A loop starts a new span, even within the same tick. */
internal class SectionClock {
    private var time = 0f
    private var entering = true

    fun reset() {
        time = 0f
        entering = true
    }

    fun advance(
        asset: AnimationAsset, by: Float, mode: AnimationPlayMode, motion: PlayedMotion?, condition: (String) -> Boolean,
    ): Float {
        val duration = asset.duration
        var remaining = by.coerceAtLeast(0f)
        do {
            val step = asset.advance(time, remaining, entering, condition) { from, to, _ -> motion?.span(from, to) }
            time = step.time
            entering = false
            if (mode != AnimationPlayMode.Loop || duration <= 0f || time < duration) break
            val rest = time - duration
            time = 0f
            entering = true
            if (rest >= remaining) break
            remaining = rest
        } while (remaining > 0f)
        return time
    }
}

/** Game-time clips may be re-anchored by an event or a section. Only the new suffix contributes movement. */
internal class AnchoredClock {
    private var previousTick: Long? = null
    private var previousPartial = 0f

    fun advance(
        layer: ClipAnimationLayerSpec, asset: AnimationAsset, context: AnimatorEvaluationContext,
        pace: Float, motion: PlayedMotion?, condition: (String) -> Boolean,
    ): Float {
        val origin = layer.anchorGameTime ?: requireNotNull(layer.startGameTime)
        val now = context.gameTicks
        val elapsed = context.secondsSince(origin).coerceAtLeast(0f) * pace
        val previous = previousTick
        val before = when {
            previous != null -> ((previous - origin).toFloat() + previousPartial).coerceAtLeast(0f) / 20f * pace
            now <= origin + 1 -> 0f
            else -> (elapsed - pace / 20f).coerceAtLeast(0f)
        }
        if (motion != null) {
            previousTick = now
            previousPartial = context.partialTick
        }
        val start = if (layer.anchorGameTime != null) layer.anchorTime else 0f
        if (!asset.hasRules) {
            if (elapsed > before) motion?.span(start + before, start + elapsed, layer.playMode)
            val time = start + elapsed
            return if (layer.playMode == AnimationPlayMode.Once || asset.duration <= 0f) time
            else wrapTime(time, asset.duration, layer.playMode, false).sampleTime
        }
        var skip = before
        return layer.advanceFromAnchor(asset, elapsed, condition) { from, to, _ ->
            val length = to - from
            if (skip < length) motion?.span(from + skip, to)
            skip = (skip - length).coerceAtLeast(0f)
        }.time
    }
}
