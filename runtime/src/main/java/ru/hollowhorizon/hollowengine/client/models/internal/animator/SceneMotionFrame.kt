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

internal class PlayedMotion(private val asset: AnimationAsset, target: PoseTarget, context: AnimatorEvaluationContext) {
    private val trajectory = SceneTrajectory(target, context.isClientSide, context)
    var delta = SceneMotion.NONE
        private set

    fun span(from: Float, to: Float, mode: AnimationPlayMode = AnimationPlayMode.Once) {
        delta = delta.then(trajectory.between(asset, from, to, mode))
    }
}

internal fun AnimatorEvaluationContext.playedMotion(asset: AnimationAsset?, target: PoseTarget): PlayedMotion? =
    if (motionFrame != null && asset != null && (asset.clips.isNotEmpty() || asset.nodes.any { it.target?.isScene == true }))
        PlayedMotion(asset, target, this) else null

/** Game-time clips may be re-anchored by an event. Only the new suffix contributes movement. */
internal class AnchoredClock {
    var elapsedTime = 0f
        private set
    private var previousTick: Long? = null
    private var previousPartial = 0f
    private var audioOrigin: Long? = null
    private var audioStart = 0f
    private var cycle = 0
    var loops = 0
        private set
    var seeking = false
        private set

    fun advance(
        layer: ClipAnimationLayerSpec, asset: AnimationAsset, context: AnimatorEvaluationContext,
        pace: Float, motion: PlayedMotion?,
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

        if (elapsed > before) motion?.span(start + before, start + elapsed, layer.playMode)
        val time = start + elapsed
        elapsedTime = time
        if (context.isClientSide) {
            val current = if (layer.playMode == AnimationPlayMode.Loop && asset.duration > 0f)
                (time / asset.duration).toInt() else 0
            seeking = if (audioOrigin == null) now > origin + 1 || start > 0f
                else audioOrigin != origin || audioStart != start || current < cycle
            loops = if (seeking) 0 else current - cycle
            cycle = current
            audioOrigin = origin
            audioStart = start
        }
        return if (layer.playMode == AnimationPlayMode.Once || asset.duration <= 0f) time
        else wrapTime(time, asset.duration, layer.playMode, false).sampleTime
    }
}
