package ru.hollowhorizon.hollowengine.common.utils.math

import net.minecraft.world.phys.AABB
import kotlin.math.max
import kotlin.math.min

/** Axis-aligned 3D bounding box in float coordinates. */
data class Bounds3f(val min: Vec3f, val max: Vec3f) {
    val size: Vec3f get() = Vec3f(max.x - min.x, max.y - min.y, max.z - min.z)
    val center: Vec3f get() = Vec3f((min.x + max.x) * 0.5f, (min.y + max.y) * 0.5f, (min.z + max.z) * 0.5f)
    val span: Float get() = max(max(max.x - min.x, max.y - min.y), max.z - min.z)

    fun merge(other: Bounds3f): Bounds3f = Bounds3f(
        Vec3f(min(min.x, other.min.x), min(min.y, other.min.y), min(min.z, other.min.z)),
        Vec3f(max(max.x, other.max.x), max(max.y, other.max.y), max(max.z, other.max.z)),
    )

    fun inflated(margin: Float): Bounds3f = Bounds3f(
        Vec3f(min.x - margin, min.y - margin, min.z - margin),
        Vec3f(max.x + margin, max.y + margin, max.z + margin),
    )

    fun transformed(matrix: Mat4f): Bounds3f = BoundsBuilder().apply { include(this@Bounds3f, matrix) }.build()!!

    fun toAABB(): AABB = AABB(
        min.x.toDouble(), min.y.toDouble(), min.z.toDouble(),
        max.x.toDouble(), max.y.toDouble(), max.z.toDouble(),
    )

    fun toPair(): Pair<Vec3f, Vec3f> = min to max

    companion object {
        fun of(pair: Pair<Vec3f, Vec3f>): Bounds3f = Bounds3f(pair.first, pair.second)
    }
}

/** Mutable accumulator for constructing a [Bounds3f] without per-corner allocations. */
class BoundsBuilder {
    private var minX = Float.POSITIVE_INFINITY
    private var minY = Float.POSITIVE_INFINITY
    private var minZ = Float.POSITIVE_INFINITY
    private var maxX = Float.NEGATIVE_INFINITY
    private var maxY = Float.NEGATIVE_INFINITY
    private var maxZ = Float.NEGATIVE_INFINITY
    private var hasBounds = false
    private val source = MutableVec3f()
    private val transformed = MutableVec3f()

    fun include(x: Float, y: Float, z: Float) {
        if (x < minX) minX = x
        if (y < minY) minY = y
        if (z < minZ) minZ = z
        if (x > maxX) maxX = x
        if (y > maxY) maxY = y
        if (z > maxZ) maxZ = z
        hasBounds = true
    }

    fun include(point: Vec3f) = include(point.x, point.y, point.z)

    fun merge(bounds: Bounds3f) {
        include(bounds.min)
        include(bounds.max)
    }

    fun include(bounds: Bounds3f, matrix: Mat4f, margin: Float = 0f) {
        val loX = bounds.min.x - margin
        val loY = bounds.min.y - margin
        val loZ = bounds.min.z - margin
        val hiX = bounds.max.x + margin
        val hiY = bounds.max.y + margin
        val hiZ = bounds.max.z + margin
        includeTransformed(loX, loY, loZ, matrix)
        includeTransformed(loX, loY, hiZ, matrix)
        includeTransformed(loX, hiY, loZ, matrix)
        includeTransformed(loX, hiY, hiZ, matrix)
        includeTransformed(hiX, loY, loZ, matrix)
        includeTransformed(hiX, loY, hiZ, matrix)
        includeTransformed(hiX, hiY, loZ, matrix)
        includeTransformed(hiX, hiY, hiZ, matrix)
    }

    private fun includeTransformed(x: Float, y: Float, z: Float, matrix: Mat4f) {
        source.set(x, y, z)
        matrix.transform(source, 1f, transformed)
        include(transformed.x, transformed.y, transformed.z)
    }

    fun build(): Bounds3f? = if (hasBounds) Bounds3f(Vec3f(minX, minY, minZ), Vec3f(maxX, maxY, maxZ)) else null
}
