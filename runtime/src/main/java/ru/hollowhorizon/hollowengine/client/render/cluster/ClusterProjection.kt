package ru.hollowhorizon.hollowengine.client.render.cluster

import org.joml.Matrix4fc
import kotlin.math.*

/** Projection of a convex volume onto the clip-space tile boundaries. */
private class TilePlanes {
    private var planes = emptyArray<Plane>()
    private var count = 0

    fun configure(projection: Matrix4fc, row: Int, tiles: Int) {
        count = tiles
        if (planes.size <= tiles) planes = Array(tiles + 1) { Plane() }
        for (i in 0..tiles) planes[i].set(projection, row, 2f * i / tiles - 1f)
    }

    /** First tile whose right plane has any part of the shape on its left. */
    fun first(volume: ClusterVolume): Int {
        var lo = 0
        var hi = count
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (planes[mid + 1].intersects(volume, -1f)) hi = mid else lo = mid + 1
        }
        return lo
    }

    /** Last tile whose left plane has any part of the shape on its right. */
    fun last(volume: ClusterVolume): Int {
        var lo = 0
        var hi = count
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (planes[mid].intersects(volume, 1f)) lo = mid + 1 else hi = mid
        }
        return lo - 1
    }
}

private class Plane {
    private var x = 0f
    private var y = 0f
    private var z = 0f
    private var w = 0f

    fun set(p: Matrix4fc, row: Int, ndc: Float) {
        x = p[0, row] - ndc * p.m03()
        y = p[1, row] - ndc * p.m13()
        z = p[2, row] - ndc * p.m23()
        w = p[3, row] - ndc * p.m33()
        val norm = sqrt(x * x + y * y + z * z)
        if (norm > 0f) {
            x /= norm
            y /= norm
            z /= norm
            w /= norm
        }
    }

    fun intersects(volume: ClusterVolume, sign: Float): Boolean =
        volume.support(x * sign, y * sign, z * sign) + w * sign >= -1e-5f * (1f + abs(w))
}

/** Reused for all lights and other volume types in a view. XY is normalized screen space. */
internal class ClusterProjection {
    private val horizontal = TilePlanes()
    private val vertical = TilePlanes()
    private val near = Plane()
    private val far = Plane()
    private var slices = emptyArray<Slice>()
    var logarithmic = false
        private set
    var zScale = 0f
        private set
    var zBias = 0f
        private set

    private var nx = 1
    private var ny = 1
    private var nz = 1
    private var refine = false

    fun configure(p: Matrix4fc, width: Int, height: Int, layers: Int) {
        nx = width
        ny = height
        nz = layers
        horizontal.configure(p, 0, nx)
        vertical.configure(p, 1, ny)
        near.set(p, 2, -1f)
        far.set(p, 2, 1f)

        val lower = depth(p, -1.0)
        val upper = depth(p, 1.0)
        val start = min(lower, upper)
        val end = max(lower, upper)
        logarithmic = p.m23() < 0f && start > 0.0 && start.isFinite()
        val first = if (logarithmic) log2(start) else start
        val last = when {
            !end.isFinite() -> first + nz
            logarithmic -> log2(end)
            else -> end
        }
        zScale = if (last > first && first.isFinite()) (nz / (last - first)).toFloat() else 0f
        zBias = if (zScale > 0f) (-first * zScale).toFloat() else 0f

        refine = p.m01() == 0f && p.m10() == 0f && p.m03() == 0f && p.m13() == 0f &&
            p.m02() == 0f && p.m12() == 0f && p.m00() != 0f && p.m11() != 0f &&
            start.isFinite() && end.isFinite() && zScale.isFinite() && zScale > 0f &&
            clipW(p, start) > 0.0 && clipW(p, end) > 0.0
        if (!refine) return
        if (slices.size < nz) slices = Array(nz) { Slice() }
        var a = start
        for (i in 0 until nz) {
            val boundary = (i + 1.0 - zBias) / zScale
            val b = if (i == nz - 1) end else if (logarithmic) 2.0.pow(boundary) else boundary
            slices[i].configure(p, nx, ny, a, b)
            a = b
        }
    }

    private fun depth(p: Matrix4fc, ndc: Double): Double {
        val divisor = p.m22() - ndc * p.m23()
        return if (divisor == 0.0) Double.POSITIVE_INFINITY else (p.m32() - ndc * p.m33()) / divisor
    }

    private fun clipW(p: Matrix4fc, d: Double) = p.m33() - d * p.m23()

    private fun layer(depth: Float, bias: Float): Int {
        val z = if (logarithmic) log2(max(1e-30f, depth)) else depth
        return (z * zScale + zBias + bias).toInt().coerceIn(0, nz - 1)
    }

    /** Add one span per touched row in each slice, or a single shared index for a full-view volume. */
    fun rasterize(id: Int, volume: ClusterVolume, rows: ClusterRows): Boolean {
        if (!near.intersects(volume, 1f) || !far.intersects(volume, -1f)) return true
        val x0 = horizontal.first(volume)
        val x1 = horizontal.last(volume)
        if (x1 < x0) return true
        val y0 = vertical.first(volume)
        val y1 = vertical.last(volume)
        if (y1 < y0) return true
        val z0 = layer(-volume.support(0f, 0f, 1f), -LAYER_MARGIN)
        val z1 = layer(volume.support(0f, 0f, -1f), LAYER_MARGIN)
        if (x0 == 0 && x1 == nx - 1 && y0 == 0 && y1 == ny - 1 && z0 == 0 && z1 == nz - 1) {
            return rows.global(id)
        }

        val center = volume.center
        for (z in z0..z1) {
            val slice = if (refine) slices[z] else null
            val dz = slice?.distanceZ(-center.z) ?: 0f
            val radiusXY2 = volume.radius * volume.radius - dz * dz
            if (radiusXY2 < 0f) continue
            for (y in y0..y1) {
                val row = (z * ny + y) * nx
                if (slice == null) {
                    if (!rows.append(row + x0, row + x1 + 1, id)) return false
                    continue
                }
                val dy = slice.distanceY(center.y, y)
                val radiusX2 = radiusXY2 - dy * dy
                if (radiusX2 < 0f) continue
                val dx = sqrt(radiusX2)
                val left = max(x0, slice.firstColumn(center.x, dx))
                val right = min(x1, slice.lastColumn(center.x, dx))
                if (left <= right && !rows.append(row + left, row + right + 1, id)) return false
            }
        }
        return true
    }

    /** Conservative view-space row bounds at both ends of a depth interval. */
    private class Slice {
        private var minY = FloatArray(0)
        private var maxY = FloatArray(0)
        private var minZ = 0f
        private var maxZ = 0f
        private var startScale = 0f
        private var endScale = 0f
        private var startBias = 0f
        private var endBias = 0f

        fun configure(p: Matrix4fc, nx: Int, ny: Int, start: Double, end: Double) {
            val padding = max(abs(start), abs(end)) * 1e-5 + 1e-5
            minZ = (start - padding).toFloat()
            maxZ = (end + padding).toFloat()
            val wa = p.m33() - minZ * p.m23()
            val wb = p.m33() - maxZ * p.m23()
            startScale = nx * 0.5f * p.m00() / wa
            endScale = nx * 0.5f * p.m00() / wb
            startBias = nx * 0.5f * (1f + (p.m30() - minZ * p.m20()) / wa)
            endBias = nx * 0.5f * (1f + (p.m30() - maxZ * p.m20()) / wb)
            if (minY.size < ny) {
                minY = FloatArray(ny)
                maxY = FloatArray(ny)
            }
            val scale = 1f / p.m11()
            var a = (-wa + minZ * p.m21() - p.m31()) * scale
            var b = (-wb + maxZ * p.m21() - p.m31()) * scale
            for (i in 0 until ny) {
                val t = 2f * (i + 1) / ny - 1f
                val c = (wa * t + minZ * p.m21() - p.m31()) * scale
                val d = (wb * t + maxZ * p.m21() - p.m31()) * scale
                minY[i] = min(min(a, b), min(c, d))
                maxY[i] = max(max(a, b), max(c, d))
                a = c
                b = d
            }
        }

        fun distanceZ(z: Float): Float = max(0f, max(minZ - z, z - maxZ))
        fun distanceY(y: Float, row: Int): Float = max(0f, max(minY[row] - y, y - maxY[row]))

        fun firstColumn(x: Float, radius: Float): Int {
            val a = x * startScale + startBias - radius * abs(startScale)
            val b = x * endScale + endBias - radius * abs(endScale)
            return (min(a, b) - 1e-4f).toInt()
        }

        fun lastColumn(x: Float, radius: Float): Int {
            val a = x * startScale + startBias + radius * abs(startScale)
            val b = x * endScale + endBias + radius * abs(endScale)
            return (max(a, b) + 1e-4f).toInt()
        }
    }

    private companion object {
        const val LAYER_MARGIN = 1e-4f
    }
}
