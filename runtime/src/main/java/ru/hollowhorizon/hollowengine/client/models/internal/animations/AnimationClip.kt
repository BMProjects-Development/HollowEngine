package ru.hollowhorizon.hollowengine.client.models.internal.animations

import ru.hollowhorizon.hollowengine.client.models.bedrock.BedrockContext
import ru.hollowhorizon.hollowengine.client.models.bedrock.Query
import ru.hollowhorizon.hollowengine.client.models.internal.animations.interpolations.Interpolator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimationPose
import ru.hollowhorizon.hollowengine.client.models.internal.animator.BonePose
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.client.utils.math.conjugate
import ru.hollowhorizon.hollowengine.common.animation.AnimCurve
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.NodeAnimationTrack
import ru.hollowhorizon.hollowengine.common.animation.NodeTrackProperty
import ru.hollowhorizon.hollowengine.common.utils.math.*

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

/** Runtime clip backed by an authored `.anim` [AnimationAsset]. */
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
        if (target == null || asset.nodes.isEmpty()) return pose
        for (track in asset.nodes) {
            when (track.property) {
                NodeTrackProperty.POSITION -> {
                    val bone = resolvePoseBone(pose, target, allowedNodes, track) ?: continue
                    val rest = resolveRest(target, track, bone.node)
                    val value = if (rest != null) {
                        sampleAbsoluteVec3(track, time, rest.translation) - rest.translation
                    } else {
                        track.valueAt(time)
                    }
                    bone.translation = (bone.translation ?: Vec3f.ZERO) + value
                }

                NodeTrackProperty.ROTATION -> {
                    val bone = resolvePoseBone(pose, target, allowedNodes, track) ?: continue
                    val rest = resolveRest(target, track, bone.node)
                    val rotation = if (rest != null) {
                        val absEuler = sampleAbsoluteVec3(track, time, rest.rotation.eulerDegreesXyz())
                        rest.rotation.conjugate() * eulerRotationXyz(absEuler)
                    } else {
                        eulerRotationXyz(track.valueAt(time))
                    }
                    bone.rotation = MutableQuatF(bone.rotation ?: QuatF.IDENTITY).mul(rotation).norm()
                }

                NodeTrackProperty.SCALE -> {
                    val bone = resolvePoseBone(pose, target, allowedNodes, track) ?: continue
                    val rest = resolveRest(target, track, bone.node)
                    val scale = if (rest != null) {
                        val absScale = sampleAbsoluteVec3(track, time, rest.scale)
                        Vec3f(
                            if (rest.scale.x in -1e-6f..1e-6f) 1f else absScale.x / rest.scale.x,
                            if (rest.scale.y in -1e-6f..1e-6f) 1f else absScale.y / rest.scale.y,
                            if (rest.scale.z in -1e-6f..1e-6f) 1f else absScale.z / rest.scale.z,
                        )
                    } else {
                        track.valueAt(time)
                    }
                    bone.scale = (bone.scale ?: Vec3f.ONES) * scale
                }

                NodeTrackProperty.WEIGHTS -> {
                    val bone = resolvePoseBone(pose, target, allowedNodes, track) ?: continue
                    val weights = track.weightsAt(time)
                    if (weights.isNotEmpty()) bone.weights = weights
                }

                NodeTrackProperty.ENABLED -> Unit
            }
        }
        return pose
    }

    private fun resolvePoseBone(
        pose: AnimationPose,
        target: PoseTarget,
        allowedNodes: Set<Int>?,
        track: NodeAnimationTrack,
    ): BonePose? {
        val nodeIndex =
            resolveNodeIndex(target, track)?.takeIf { allowedNodes == null || it in allowedNodes } ?: return null
        return pose[nodeIndex] ?: pose.bone(nodeIndex).also { it.cover = 1f }
    }

    private fun resolveRest(target: PoseTarget, track: NodeAnimationTrack, nodeIndex: Int): TrsTransformF? =
        if (track.absoluteOrigin) target.poseNodesByIndex[nodeIndex]?.let(target::restTransformOf) else null

    private fun sampleAbsoluteVec3(track: NodeAnimationTrack, time: Float, fallback: Vec3f): Vec3f {
        var x = fallback.x
        var y = fallback.y
        var z = fallback.z
        for (curve in track.curves) {
            if (!curve.visible || curve.keys.isEmpty()) continue
            val animCurve = AnimCurve(curve.keys)
            when (curve.channel) {
                0 -> x = animCurve.valueAt(time, x)
                1 -> y = animCurve.valueAt(time, y)
                2 -> z = animCurve.valueAt(time, z)
            }
        }
        return Vec3f(x, y, z)
    }

    private fun resolveNodeIndex(
        target: PoseTarget,
        track: NodeAnimationTrack,
    ): Int? {
        track.target?.let { return target.nodeIndex(it) }
        if (track.path.isNotEmpty()) return target.nodeIndex(track.path)
        if (track.node.isNotBlank()) return target.nodeIndex(track.node)
        return target.root?.let(target::nodeIndex)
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
