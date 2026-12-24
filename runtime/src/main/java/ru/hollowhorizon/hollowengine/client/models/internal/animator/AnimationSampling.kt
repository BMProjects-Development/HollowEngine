package ru.hollowhorizon.hollowengine.client.models.internal.animator

import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.AnimationNla

/** Playback resolves its clock and weight before sampling. Sampling never advances playback or emits events. */
internal fun AnimationClip.sampleAt(
    target: PoseTarget, context: AnimatorEvaluationContext, seconds: Float, allowed: Set<Int>, weight: Float,
    audioSource: Any? = null, speed: Float = 1f, loops: Int = 0, seek: Boolean = false,
): AnimationPose {
    val authored = asset ?: return samplePose(target, seconds, allowed, context.molang)
    val first = context.animations.size
    val pose = authored.sampleAt(target, context, seconds, allowed, weight)
    if (context.isClientSide && audioSource != null && context.animations.size > first &&
        (authored.audio.isNotEmpty() || authored.clips.isNotEmpty())) {
        context.animations.last().let {
            it.audioSource = audioSource
            it.audioSpeed = speed
            it.audioLoops = loops
            it.audioSeek = seek
        }
    }
    return pose
}

internal fun AnimationAsset.sampleAt(
    target: PoseTarget, context: AnimatorEvaluationContext, seconds: Float, allowed: Set<Int>, weight: Float,
): AnimationPose {
    val client = context.isClientSide
    AnimationNla.collectMoments(this, seconds, weight, target, client, context.animations)
    val pose = AnimationPose()
    if (nodes.isNotEmpty() || clips.isNotEmpty()) {
        AnimationNla.sampleAssetInto(this, pose, target, seconds, allowed, context.molang, client)
    }
    return pose
}
