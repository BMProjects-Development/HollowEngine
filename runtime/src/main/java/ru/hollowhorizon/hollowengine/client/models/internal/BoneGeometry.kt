package ru.hollowhorizon.hollowengine.client.models.internal

import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.BoundsBuilder
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

/**
 * What is the volume occupied by the geometry of each bone in the space associated with that bone?
 */
object BoneGeometry {
    private const val WEIGHT_THRESHOLD = 0.3f

    fun of(model: Model): Map<Int, Bounds3f> {
        val bounds = HashMap<Int, BoundsBuilder>()

        model.walkNodes().forEach { node ->
            val mesh = node.mesh ?: return@forEach
            val skin = node.skin

            mesh.primitives.forEach { primitive ->
                if (skin != null && primitive.hasSkinning) skinned(primitive, skin, bounds)
                else rigid(node, primitive, bounds)
            }
        }

        return bounds.mapNotNull { (bone, box) -> box.build()?.let { bone to it } }.toMap()
    }

    /** Measures the vertices of a single skinned [primitive] in the space of each influencing [skin] joint. */
    internal fun skinnedBounds(primitive: Primitive, skin: Skin): Map<Int, Bounds3f> {
        if (!primitive.hasSkinning) return emptyMap()
        val bounds = HashMap<Int, BoundsBuilder>()
        skinned(primitive, skin, bounds)
        return bounds.mapNotNull { (bone, box) -> box.build()?.let { bone to it } }.toMap()
    }

    private fun rigid(node: NodeDefinition, primitive: Primitive, bounds: MutableMap<Int, BoundsBuilder>) {
        val local = primitive.localBounds ?: return
        bounds.getOrPut(node.index, ::BoundsBuilder).merge(local)
    }

    private fun skinned(primitive: Primitive, skin: Skin, bounds: MutableMap<Int, BoundsBuilder>) {
        val positions = primitive.positions ?: return
        val joints = primitive.joints ?: return
        val weights = primitive.jointWeights ?: return
        val inBone = MutableVec3f()

        positions.indices.forEach { vertex ->
            val influences = joints.getOrNull(vertex) ?: return@forEach
            val strengths = weights.getOrNull(vertex) ?: return@forEach
            val position = positions[vertex]

            add(influences.x, strengths.x, position, skin, bounds, inBone)
            add(influences.y, strengths.y, position, skin, bounds, inBone)
            add(influences.z, strengths.z, position, skin, bounds, inBone)
            add(influences.w, strengths.w, position, skin, bounds, inBone)
            primitive.additionalSkinWeights?.getOrNull(vertex)?.forEach { extra ->
                add(extra.joint, extra.weight, position, skin, bounds, inBone)
            }
        }
    }

    private fun add(
        joint: Int,
        weight: Float,
        position: Vec3f,
        skin: Skin,
        bounds: MutableMap<Int, BoundsBuilder>,
        scratch: MutableVec3f,
    ) {
        if (weight < WEIGHT_THRESHOLD) return

        val node = skin.jointsIds.getOrNull(joint) ?: return
        skin.inverseBindMatrices[joint].transform(position, 1f, scratch)
        bounds.getOrPut(node, ::BoundsBuilder).include(scratch)
    }
}
