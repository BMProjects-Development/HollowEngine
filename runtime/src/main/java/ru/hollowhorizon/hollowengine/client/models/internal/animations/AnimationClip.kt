package ru.hollowhorizon.hollowengine.client.models.internal.animations

import ru.hollowhorizon.hollowengine.client.models.bedrock.BedrockContext
import ru.hollowhorizon.hollowengine.client.models.bedrock.Query
import ru.hollowhorizon.hollowengine.client.models.internal.animations.interpolations.Interpolator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimationPose
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.AnimationNla
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec4f

/**
 * Unified runtime animation clip contract, implemented both by baked model clips (`.gltf`, `.glb`, `.bbmodel`,
 * `.animation.json`) and authored `.anim` [AnimationAsset]s.
 */
interface AnimationClip {
    val name: String
    val duration: Float
    val nodes: Map<Int, AnimationData> get() = emptyMap()
    val poseTransform: ((AnimationPose) -> Unit)? get() = null

    /** Authored `.anim` asset when this clip carries sceneOps, property tracks, events, or sections. */
    val asset: AnimationAsset? get() = null

    /** Samples node transforms and morph weights for [target] at [time] seconds. */
    fun samplePose(
        target: PoseTarget?,
        time: Float,
        allowedNodes: Set<Int>? = null,
        context: BedrockContext = BedrockContext(Query.EMPTY),
    ): AnimationPose
}

/** Dense baked animation clip imported from a 3D model or Bedrock animation file. */
class BakedAnimationClip(
    override val name: String,
    override val nodes: Map<Int, AnimationData>,
    override val duration: Float = nodes.values.maxOfOrNull { it.duration } ?: 0f,
    override val poseTransform: ((AnimationPose) -> Unit)? = null,
) : AnimationClip {
    override fun samplePose(
        target: PoseTarget?,
        time: Float,
        allowedNodes: Set<Int>?,
        context: BedrockContext,
    ): AnimationPose {
        val pose = AnimationPose()
        val timed = context.atAnimationTime(time)
        nodes.forEach { (node, channels) ->
            if (allowedNodes != null && node !in allowedNodes && poseTransform == null) return@forEach
            val bone = pose.bone(node)
            channels.translation?.let { bone.translation = Vec3f(it.compute(time, timed)) }
            channels.rotation?.let { bone.rotation = QuatF(it.compute(time, timed)) }
            channels.scale?.let { bone.scale = Vec3f(it.compute(time, timed)) }
            channels.weights?.let { bone.weights = it.compute(time, timed).copyOf() }
        }
        poseTransform?.invoke(pose)
        if (allowedNodes != null) pose.retainNodes(allowedNodes)
        return pose
    }

    override fun toString() = name
}

/** Runtime clip backed by an authored `.anim` [AnimationAsset], including nested NLA [AnimationAsset.clips]. */
class AuthoredAnimationClip(
    override val name: String,
    override val asset: AnimationAsset,
) : AnimationClip {
    override val duration: Float get() = asset.duration

    override fun samplePose(
        target: PoseTarget?,
        time: Float,
        allowedNodes: Set<Int>?,
        context: BedrockContext,
    ): AnimationPose {
        val pose = AnimationPose()
        if (target == null || (asset.clips.isEmpty() && asset.nodes.isEmpty())) return pose
        AnimationNla.sampleAssetInto(asset, pose, target, time, allowedNodes, context)
        return pose
    }

    override fun toString() = name
}

/** Factory preserving concise construction of dense baked clips from model loaders and tests. */
fun AnimationClip(
    name: String,
    nodes: Map<Int, AnimationData>,
    duration: Float = nodes.values.maxOfOrNull { it.duration } ?: 0f,
    poseTransform: ((AnimationPose) -> Unit)? = null,
): AnimationClip = BakedAnimationClip(name, nodes, duration, poseTransform)

fun Vec3f.array(): FloatArray = floatArrayOf(x, y, z)

fun QuatF.array(): FloatArray = floatArrayOf(x, y, z, w)

fun Vec4f.array(): FloatArray = floatArrayOf(x, y, z, w)

class AnimationData(
    var translation: Interpolator<Vec3f>?,
    var rotation: Interpolator<QuatF>?,
    var scale: Interpolator<Vec3f>?,
    var weights: Interpolator<FloatArray>?,
) {
    val duration by lazy {
        maxOf(
            translation?.duration ?: 0f,
            rotation?.duration ?: 0f,
            scale?.duration ?: 0f,
            weights?.duration ?: 0f,
        )
    }
}

enum class AnimationTarget { TRANSLATION, ROTATION, SCALE, WEIGHTS }
