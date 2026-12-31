package ru.hollowhorizon.hollowengine.client.render.volumetric.geometry

import org.joml.Matrix4f
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.models.gltf.GltfMesh
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.MeshPose
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.BoundsBuilder
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

/** Local bounds before vertex shader displacement. Null means the pose cannot safely be culled. */
internal fun MeshPose.posedBounds(): Bounds3f? = deformationBounds

/**
 * Nonnegative skin weights place each vertex in the convex hull of its joint transforms.
 * Transform the box of points influenced by each joint after expanding it by weighted morph deltas.
 */
internal class DeformationBounds private constructor(
    private val source: Bounds3f,
    private val joints: List<Joint>,
    private val deltas: List<Delta>,
) {
    private class Joint(val index: Int, val bounds: Bounds3f)
    private class Delta(val target: Int, val bounds: Bounds3f)

    fun evaluate(weights: FloatArray, matrices: FloatArray?): Bounds3f? {
        val low = Vector3f()
        val high = Vector3f()
        for (delta in deltas) {
            val weight = weights.getOrNull(delta.target) ?: return null
            if (!weight.isFinite()) return null
            if (weight == 0f) continue
            val min = if (weight < 0f) delta.bounds.max else delta.bounds.min
            val max = if (weight < 0f) delta.bounds.min else delta.bounds.max
            low.add(min.x * weight, min.y * weight, min.z * weight)
            high.add(max.x * weight, max.y * weight, max.z * weight)
        }
        if (!low.isFinite || !high.isFinite) return null
        if (joints.isEmpty()) {
            val a = source.min
            val b = source.max
            low.add(a.x, a.y, a.z)
            high.add(b.x, b.y, b.z)
            if (!low.isFinite || !high.isFinite) return null
            return Bounds3f(Vec3f(low.x, low.y, low.z), Vec3f(high.x, high.y, high.z))
        }

        matrices ?: return null
        val matrix = Matrix4f()
        val min = Vector3f()
        val max = Vector3f()
        val result = BoundsBuilder()
        for (joint in joints) {
            if (joint.index !in 0 until matrices.size / 16) return null
            matrix.set(matrices, joint.index * 16)
            if (matrix.m03() != 0f || matrix.m13() != 0f || matrix.m23() != 0f || !(matrix.m33() > 0f)) return null
            val a = joint.bounds.min
            val b = joint.bounds.max
            matrix.transformAab(a.x + low.x, a.y + low.y, a.z + low.z,
                b.x + high.x, b.y + high.y, b.z + high.z, min, max)
            min.div(matrix.m33())
            max.div(matrix.m33())
            if (!min.isFinite || !max.isFinite) return null
            result.include(min.x, min.y, min.z)
            result.include(max.x, max.y, max.z)
        }
        return result.build()
    }

    companion object {
        fun of(primitive: Primitive): DeformationBounds? {
            val source = primitive.localBounds ?: return null
            val joints = if (primitive.hasSkinning) influences(primitive) ?: return null else emptyList()
            val deltas = mutableListOf<Delta>()
            for ((target, attributes) in primitive.morphTargets.withIndex()) {
                val data = attributes[GltfMesh.Primitive.ATTRIBUTE_POSITION] ?: continue
                if (data.size != primitive.positionsCount) return null
                val range = BoundsBuilder()
                range.include(0f, 0f, 0f)
                for (i in data.indices step 3) {
                    if (!data[i].isFinite() || !data[i + 1].isFinite() || !data[i + 2].isFinite()) return null
                    range.include(data[i], data[i + 1], data[i + 2])
                }
                deltas += Delta(target, checkNotNull(range.build()))
            }
            return DeformationBounds(source, joints, deltas)
        }

        private fun influences(primitive: Primitive): List<Joint>? {
            val retained = primitive.texturedSurface
            val positions = primitive.positions ?: retained?.positions ?: return null
            val joints = primitive.joints ?: retained?.joints ?: return null
            val weights = primitive.jointWeights ?: retained?.weights ?: return null
            val additional = primitive.additionalSkinWeights ?: retained?.additionalWeights
            val builders = mutableMapOf<Int, BoundsBuilder>()
            for (i in positions.indices) {
                val p = positions[i]
                val indices = joints.getOrNull(i) ?: return null
                val values = weights.getOrNull(i) ?: return null
                if (!p.x.isFinite() || !p.y.isFinite() || !p.z.isFinite()) return null
                var influenced = false
                fun include(index: Int, weight: Float): Boolean {
                    if (weight == 0f) return true
                    if (index < 0 || !weight.isFinite() || weight < 0f) return false
                    builders.getOrPut(index, ::BoundsBuilder).include(p)
                    influenced = true
                    return true
                }
                if (!include(indices.x, values.x) || !include(indices.y, values.y) ||
                    !include(indices.z, values.z) || !include(indices.w, values.w)) return null
                for (extra in additional?.getOrNull(i).orEmpty()) {
                    if (!include(extra.joint, extra.weight)) return null
                }
                if (!influenced) return null
            }
            return builders.map { (index, builder) -> Joint(index, checkNotNull(builder.build())) }
        }
    }
}
