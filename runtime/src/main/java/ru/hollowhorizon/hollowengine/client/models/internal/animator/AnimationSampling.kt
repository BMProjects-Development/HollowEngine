package ru.hollowhorizon.hollowengine.client.models.internal.animator

import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.AnimationNla

/** Playback resolves its clock and weight before sampling. Sampling never advances playback or emits events. */
internal fun AnimationClip.sampleAt(
    target: PoseTarget, context: AnimatorEvaluationContext, seconds: Float, allowed: Set<Int>, weight: Float,
): AnimationPose = asset?.sampleAt(target, context, seconds, allowed, weight)
    ?: samplePose(target, seconds, allowed, context.molang)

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
