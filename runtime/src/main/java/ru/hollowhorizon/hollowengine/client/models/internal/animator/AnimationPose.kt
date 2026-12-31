package ru.hollowhorizon.hollowengine.client.models.internal.animator

import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimationPose.Companion.mix
import ru.hollowhorizon.hollowengine.common.animation.SceneMotion
import ru.hollowhorizon.hollowengine.common.models.LayerBlendMode
import ru.hollowhorizon.hollowengine.common.scene.SceneConstraintSolver
import ru.hollowhorizon.hollowengine.common.scene.pose.ScenePoseModel
import ru.hollowhorizon.hollowengine.common.utils.math.*

class AnimationPose {
    internal var motion = SceneMotion.NONE
    private val bones = linkedMapOf<Int, BonePose>()
    private var nested: MutableMap<ScenePoseModel, AnimationPose>? = null

    val entries: Collection<Map.Entry<Int, BonePose>> get() = bones.entries
    internal val nestedPoses: Map<ScenePoseModel, AnimationPose> get() = nested ?: emptyMap()
    val isEmpty: Boolean get() = bones.isEmpty() && (nested?.values?.all(AnimationPose::isEmpty) ?: true)

    fun bone(index: Int): BonePose = bones.getOrPut(index) { BonePose(index) }

    operator fun get(index: Int): BonePose? = bones[index]

    internal fun nestedPose(model: ScenePoseModel): AnimationPose =
        (nested ?: LinkedHashMap<ScenePoseModel, AnimationPose>().also { nested = it })
            .getOrPut(model, ::AnimationPose)

    internal fun nestedPoseOrNull(model: ScenePoseModel): AnimationPose? = nested?.get(model)

    fun clear() {
        motion = SceneMotion.NONE
        bones.clear()
        nested?.clear()
    }

    internal fun retainNodes(allowedNodes: Set<Int>) {
        bones.keys.retainAll(allowedNodes)
    }

    companion object {
        private val EMPTY = AnimationPose()

        fun mix(first: AnimationPose, second: AnimationPose, factor: Float): AnimationPose {
            val result = AnimationPose()
            val clamped = factor.coerceIn(0f, 1f)
            result.motion = first.motion.blend(second.motion, clamped, crossfade = true)
            val nodeIds = first.entries.map { it.key }.toMutableSet().also { ids ->
                ids += second.entries.map { it.key }
            }

            nodeIds.forEach { node ->
                val a = first[node]
                val b = second[node]
                val mixed = result.bone(node)

                mixed.translation = when {
                    a?.translation != null && b?.translation != null -> Vec3f(a.translation!!).mix(
                        b.translation!!,
                        clamped
                    )

                    b?.translation != null -> Vec3f.ZERO.mix(b.translation!!, clamped)
                    a?.translation != null -> Vec3f(a.translation!!).mix(Vec3f.ZERO, clamped)
                    else -> null
                }
                mixed.rotation = when {
                    a?.rotation != null && b?.rotation != null -> QuatF(a.rotation!!).mix(b.rotation!!, clamped)
                    b?.rotation != null -> QuatF.IDENTITY.mix(b.rotation!!, clamped)
                    a?.rotation != null -> QuatF(a.rotation!!).mix(QuatF.IDENTITY, clamped)
                    else -> null
                }
                mixed.scale = when {
                    a?.scale != null && b?.scale != null -> Vec3f(a.scale!!).mix(b.scale!!, clamped)
                    b?.scale != null -> Vec3f.ONES.mix(b.scale!!, clamped)
                    a?.scale != null -> Vec3f(a.scale!!).mix(Vec3f.ONES, clamped)
                    else -> null
                }
                if (a?.scaleOffset != null || b?.scaleOffset != null) {
                    mixed.scaleOffset = (a?.scaleOffset ?: Vec3f.ZERO).mix(b?.scaleOffset ?: Vec3f.ZERO, clamped)
                }
                mixed.weights = mixWeights(a?.weights, b?.weights, clamped)
            }

            if (first.nestedPoses.isNotEmpty() || second.nestedPoses.isNotEmpty()) {
                val models = LinkedHashSet<ScenePoseModel>(first.nestedPoses.size + second.nestedPoses.size)
                models.addAll(first.nestedPoses.keys)
                models.addAll(second.nestedPoses.keys)
                for (model in models) {
                    val mixedNested = mix(first.nestedPoseOrNull(model) ?: EMPTY, second.nestedPoseOrNull(model) ?: EMPTY, clamped)
                    if (!mixedNested.isEmpty) {
                        val map = result.nested ?: LinkedHashMap<ScenePoseModel, AnimationPose>().also { result.nested = it }
                        map[model] = mixedNested
                    }
                }
            }

            return result
        }

        /**
         * [poses] averaged by [weights], which need not sum to one. As in [mix], a pose that leaves a bone
         * alone counts as holding it at rest.
         */
        fun blend(poses: List<AnimationPose>, weights: List<Float>): AnimationPose {
            if (poses.size == 1) return poses[0]
            val result = AnimationPose()
            val total = weights.sum()
            if (total <= 0f) return result
            var accumulated = 0f
            for ((i, pose) in poses.withIndex()) {
                if (weights[i] <= 0f) continue
                accumulated += weights[i]
                result.motion = result.motion.blend(pose.motion, weights[i] / accumulated, crossfade = true)
            }

            val nodes = LinkedHashSet<Int>()
            poses.forEach { pose -> pose.entries.forEach { nodes += it.key } }
            nodes.forEach { node ->
                val bones = poses.map { it[node] }
                val blended = result.bone(node)

                if (bones.any { it?.translation != null }) {
                    val sum = MutableVec3f()
                    bones.forEachIndexed { i, bone -> sum += (bone?.translation ?: Vec3f.ZERO) * (weights[i] / total) }
                    blended.translation = sum
                }
                if (bones.any { it?.rotation != null }) {
                    val sum = MutableQuatF(0f, 0f, 0f, 0f)
                    bones.forEachIndexed { i, bone ->
                        val rotation = bone?.rotation ?: QuatF.IDENTITY
                        val weight = weights[i] / total
                        sum += rotation * if (sum.dot(rotation) < 0f) -weight else weight
                    }
                    blended.rotation = sum.norm()
                }
                if (bones.any { it?.scale != null }) {
                    val sum = MutableVec3f()
                    bones.forEachIndexed { i, bone -> sum += (bone?.scale ?: Vec3f.ONES) * (weights[i] / total) }
                    blended.scale = sum
                    if (bones.any { it?.scaleOffset != null }) {
                        val offset = MutableVec3f()
                        bones.forEachIndexed { i, bone -> bone?.scaleOffset?.let { offset += it * (weights[i] / total) } }
                        blended.scaleOffset = offset
                    }
                }
                if (bones.any { it?.weights != null }) {
                    val size = bones.maxOf { it?.weights?.size ?: 0 }
                    blended.weights = FloatArray(size) { index ->
                        bones.indices.sumOf { i ->
                            ((bones[i]?.weights?.getOrNull(index) ?: 0f) * weights[i] / total).toDouble()
                        }.toFloat()
                    }
                }
            }

            if (poses.any { it.nestedPoses.isNotEmpty() }) {
                val models = LinkedHashSet<ScenePoseModel>()
                poses.forEach { models.addAll(it.nestedPoses.keys) }
                for (model in models) {
                    val subPoses = poses.map { it.nestedPoseOrNull(model) ?: EMPTY }
                    val blendedNested = blend(subPoses, weights)
                    if (!blendedNested.isEmpty) {
                        val map = result.nested ?: LinkedHashMap<ScenePoseModel, AnimationPose>().also { result.nested = it }
                        map[model] = blendedNested
                    }
                }
            }

            return result
        }
    }
}

class BonePose(val node: Int) {
    var translation: Vec3f? = null
    var rotation: QuatF? = null
    var scale: Vec3f? = null
    var scaleOffset: Vec3f? = null
    var weights: FloatArray? = null
    var cover: Float = 1f
}

fun applyAnimationPose(
    pose: AnimationPose,
    target: PoseTarget,
    blendMode: LayerBlendMode,
    weight: Float,
    referencePose: AnimationPose? = null,
) {
    if (pose.isEmpty || weight <= 0f) return
    val clampedWeight = weight.coerceIn(0f, 1f)
    val nodes = target.poseNodesByIndex

    pose.entries.forEach { (nodeIndex, bonePose) ->
        val runtimeNode = nodes[nodeIndex] ?: return@forEach
        if (!target.acceptsPose(runtimeNode)) return@forEach
        SceneConstraintSolver.restore(runtimeNode)
        target.markNodeAnimated(nodeIndex)
        val base = target.restTransformOf(runtimeNode)
        val transform = runtimeNode.localTransform
        val reference = referencePose?.get(nodeIndex)
        val boneWeight = clampedWeight * bonePose.cover.coerceIn(0f, 1f)

        when (blendMode) {
            LayerBlendMode.Override -> transform.applyOverride(bonePose, base, boneWeight)
            LayerBlendMode.Additive -> transform.applyAdditive(bonePose, reference, boneWeight)
        }
        transform.markDirty()

        bonePose.weights?.let { weights ->
            target.applyMorphWeights(nodeIndex, weights, reference?.weights, blendMode, boneWeight)
        }
    }

    if (pose.nestedPoses.isNotEmpty()) {
        for ((nestedModel, nestedPose) in pose.nestedPoses) {
            if (nestedPose.isEmpty || !nestedModel.isMounted) continue
            val subTarget = nestedModel.prepareInstance()?.poseTarget() ?: continue
            applyAnimationPose(
                pose = nestedPose,
                target = subTarget,
                blendMode = blendMode,
                weight = clampedWeight,
                referencePose = referencePose?.nestedPoseOrNull(nestedModel),
            )
            nestedModel.onPosed()
        }
    }
}

private fun TrsTransformF.applyOverride(pose: BonePose, base: TrsTransformF, weight: Float) {
    pose.translation?.let { sampled ->
        val target = Vec3f(base.translation).add(sampled, MutableVec3f())
        translation.set(Vec3f(translation).mix(target, weight))
    }

    pose.rotation?.let { sampled ->
        val target = MutableQuatF(base.rotation).mul(sampled).norm()
        rotation.set(QuatF(rotation).mix(target, weight))
    }

    pose.scale?.let { sampled ->
        val target = Vec3f(base.scale).mul(sampled, MutableVec3f())
        pose.scaleOffset?.let { target += it }
        scale.set(Vec3f(scale).mix(target, weight))
    }
}

private fun TrsTransformF.applyAdditive(
    pose: BonePose,
    reference: BonePose?,
    weight: Float,
) {
    pose.translation?.let { sampled ->
        val referenceTranslation = reference?.translation ?: Vec3f.ZERO
        val delta = Vec3f.ZERO.mix(sampled - referenceTranslation, weight)
        translation.set(Vec3f(translation).add(delta, MutableVec3f()))
    }

    pose.rotation?.let { sampled ->
        val referenceRotation = reference?.rotation ?: QuatF.IDENTITY
        val delta = QuatF.IDENTITY.mix(MutableQuatF(referenceRotation).invert().mul(sampled), weight)
        rotation.set(MutableQuatF(rotation).mul(delta).norm())
    }

    pose.scale?.let { sampled ->
        val referenceScale = reference?.scale ?: Vec3f.ONES
        val delta = Vec3f.ONES.mix(sampled / referenceScale, weight)
        scale.set(Vec3f(scale).mul(delta, MutableVec3f()))
        if (pose.scaleOffset != null || reference?.scaleOffset != null) {
            scale += ((pose.scaleOffset ?: Vec3f.ZERO) - (reference?.scaleOffset ?: Vec3f.ZERO)) * weight
        }
    }
}

internal fun blendWeights(
    current: FloatArray,
    sampled: FloatArray,
    reference: FloatArray,
    blendMode: LayerBlendMode,
    weight: Float,
) {
    val count = minOf(current.size, sampled.size)
    for (index in 0 until count) {
        current[index] = when (blendMode) {
            LayerBlendMode.Override -> current[index] + (sampled[index] - current[index]) * weight
            LayerBlendMode.Additive -> current[index] + (sampled[index] - reference.getOrElse(index) { 0f }) * weight
        }
    }
}

private fun mixWeights(first: FloatArray?, second: FloatArray?, factor: Float): FloatArray? {
    if (first == null && second == null) return null
    val size = maxOf(first?.size ?: 0, second?.size ?: 0)
    return FloatArray(size) { index ->
        val a = first?.getOrNull(index) ?: 0f
        val b = second?.getOrNull(index) ?: 0f
        a + (b - a) * factor
    }
}
