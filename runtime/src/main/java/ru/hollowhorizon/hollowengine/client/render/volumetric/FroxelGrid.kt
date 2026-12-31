package ru.hollowhorizon.hollowengine.client.render.volumetric

import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector3f
import org.joml.Vector4f
import ru.hollowhorizon.hollowengine.common.config.VolumeQuality
import kotlin.math.*

/** Perspective slices measure distance from the projected eye. Orthographic slices use -view Z. */
internal class FroxelGrid(
    val projection: Matrix4fc, width: Int, height: Int, val quality: VolumeQuality, limit: Int,
    private val viewDistance: Float, private val depthBias: Float = DEFAULT_DEPTH_BIAS,
) {
    private val pos = Vector3f()
    private val clip = Vector4f()
    val inverse = Matrix4f(projection).invert()
    val perspective = projection.m03() != 0f || projection.m13() != 0f || projection.m23() != 0f
    val canReduceDepth = if (perspective) inverse.m23() < 0f else
        inverse.m03() == 0f && inverse.m13() == 0f && inverse.m02() == 0f && inverse.m12() == 0f && inverse.m22() < 0f
    val viewRay = rayMatrix()
    private val eye = viewRay.getTranslation(Vector3f())
    private val viewMin = Vector3f()
    private val viewMax = Vector3f()
    private val widthScale = projection.getRow(0, pos).length()
    private val heightScale = projection.getRow(1, pos).length()
    val depthScale = if (perspective) projection.getRow(3, pos).length() else 1f
    val maxRayScale = if (perspective) sqrt((0..3).maxOf { corner ->
        val u = if (corner and 1 == 0) -1f else 1f
        val v = if (corner and 2 == 0) -1f else 1f
        viewRay.transformDirection(pos.set(u, v, 1f)).lengthSquared()
    }) else 1f
    private val dimensions = dimensions(width, height, quality, limit)
    val x = dimensions.first
    val y = dimensions.second
    val z = quality.slices
    val layers = z + EXTRA_LAYERS
    private val nearClip = depth(-1f).coerceAtLeast(0f)
    private val farClip = depth(1f)
    private val near = nearClip / depthScale
    private val far = farClip * maxRayScale
    private var front = Float.POSITIVE_INFINITY
    private var back = 0f
    private var minX = x
    private var minY = y
    private var maxX = 0
    private var maxY = 0
    init {
        require(depthBias.isFinite() && depthBias > 0f)
    }

    val params = Vector4f()
    val jitter = Vector4f(0f)
    val previousClip = Matrix4f()
    val valid get() = front < back
    var firstLayer = 0
        private set
    var layerLimit = 0
        private set

    /**
     * Maps (ndc.xy * clipW, clipW, 1) to view space. The projection can include translation from
     * walking. Solve the inverse projection's homogeneous row for clip Z so every ray starts at
     * the transformed eye. Orthographic rays instead solve for a fixed view-space Z.
     */
    private fun rayMatrix(): Matrix4f {
        val axis = inverse.getColumn(2, Vector4f())
        axis.div(if (perspective) axis.w else -axis.z)
        val result = Matrix4f().setColumn(if (perspective) 3 else 2, axis)
        val column = Vector4f()
        for (i in 0..3) {
            if (i == 2) continue
            inverse.getColumn(i, column)
            if (perspective) column.fma(-column.w, axis)
            else column.fma(column.z, axis).div(inverse.m33())
            result.setColumn(if (perspective && i == 3) 2 else i, column)
        }
        return result
    }

    private fun depth(ndc: Float): Float {
        val p = inverse.transform(clip.set(0f, 0f, ndc, 1f))
        if (!perspective) return -p.z / p.w
        if (ndc > 0f) {
            if (p.w <= 0f || abs(p.w - 1f / viewDistance) <= 4f * inverse.m33().ulp) return viewDistance
        }
        return 1f / p.w
    }

    /** Project the local AABB with a world-space shell, including boxes crossing the near plane. */
    fun project(matrix: Matrix4fc, min: Vector3f, max: Vector3f, margin: Float): FroxelBounds? {
        var lowX = Float.POSITIVE_INFINITY
        var lowY = Float.POSITIVE_INFINITY
        var highX = Float.NEGATIVE_INFINITY
        var highY = Float.NEGATIVE_INFINITY
        var lowZ = Float.POSITIVE_INFINITY
        var highZ = Float.NEGATIVE_INFINITY
        var maxDistanceSquared = 0f
        if (perspective) {
            viewMin.set(Float.POSITIVE_INFINITY)
            viewMax.set(Float.NEGATIVE_INFINITY)
        }
        val padX = margin * widthScale
        val padY = margin * heightScale
        val padZ = margin * depthScale
        val padW = if (perspective) padZ else 0f
        var left = Float.POSITIVE_INFINITY
        var right = Float.NEGATIVE_INFINITY
        var bottom = Float.POSITIVE_INFINITY
        var top = Float.NEGATIVE_INFINITY
        for (i in 0..7) {
            fun side(bit: Int, a: Float, b: Float) = if (i and bit == 0) a else b
            pos.set(side(1, min.x, max.x), side(2, min.y, max.y), side(4, min.z, max.z))
            matrix.transformPosition(pos)
            if (perspective) {
                viewMin.min(pos)
                viewMax.max(pos)
                maxDistanceSquared = max(maxDistanceSquared, pos.distanceSquared(eye))
            }
            projection.transform(clip.set(pos, 1f))
            val depth = if (perspective) clip.w else -pos.z
            lowZ = min(lowZ, depth - padZ)
            highZ = max(highZ, depth + padZ)
            left = min(left, clip.x)
            right = max(right, clip.x)
            bottom = min(bottom, clip.y)
            top = max(top, clip.y)
            if (!perspective || lowZ > nearClip) {
                val u = clip.x / clip.w
                val v = clip.y / clip.w
                val du = (padX + abs(u) * padW) / (clip.w - padW)
                val dv = (padY + abs(v) * padW) / (clip.w - padW)
                lowX = min(lowX, u - du)
                highX = max(highX, u + du)
                lowY = min(lowY, v - dv)
                highY = max(highY, v + dv)
            }
        }
        lowZ = max(lowZ, nearClip)
        highZ = min(highZ, farClip)
        if (!(lowZ < highZ) || !highZ.isFinite()) return null
        if (perspective && lowZ == nearClip) {
            lowX = (left - padX) / if (left < padX) lowZ else highZ
            highX = (right + padX) / if (right > -padX) lowZ else highZ
            lowY = (bottom - padY) / if (bottom < padY) lowZ else highZ
            highY = (top + padY) / if (top > -padY) lowZ else highZ
        }
        if (!(lowX < highX && lowY < highY)) return null
        if (lowX >= 1f || highX <= -1f || lowY >= 1f || highY <= -1f) return null
        if (perspective) {
            val closest = pos.set(eye).max(viewMin).min(viewMax)
            lowZ = max(lowZ / depthScale, closest.distance(eye) - margin)
            highZ = min(highZ * maxRayScale, sqrt(maxDistanceSquared) + margin)
            if (!(lowZ < highZ)) return null
        }
        fun lower(u: Float, n: Int) = max(0, floor((max(-1f, u) + 1f) * n * 0.5f).toInt() - 1)
        fun upper(u: Float, n: Int) = min(n, ceil((min(1f, u) + 1f) * n * 0.5f).toInt() + 1)
        front = min(front, lowZ)
        back = max(back, highZ)
        val area = FroxelBounds(lower(lowX, x), lower(lowY, y), upper(highX, x), upper(highY, y), lowZ, highZ)
        minX = min(minX, area.left)
        minY = min(minY, area.bottom)
        maxX = max(maxX, area.right)
        maxY = max(maxY, area.top)
        return area
    }

    fun coverView(): FroxelBounds {
        front = near
        back = far
        minX = 0
        minY = 0
        maxX = x
        maxY = y
        return occupied()
    }

    fun sameResolution(other: FroxelGrid) = x == other.x && y == other.y && z == other.z

    fun occupied() = FroxelBounds(minX, minY, maxX, maxY, front, back)

    fun finish() {
        check(valid)
        val a = coordinate(if (perspective) near else front)
        val step = (coordinate(if (perspective) far else back) - a).coerceAtLeast(1e-5f) / z
        params.set(a, step, 1f / layers, if (perspective) depthBias else 0f)
        firstLayer = startAt(front)
        layerLimit = endAt(back)
    }

    private fun coordinate(depth: Float) = if (perspective) ln1p(depth / depthBias) else depth
    fun sliceDepth(index: Float): Float {
        val q = params.x + params.y * index
        return if (perspective) depthBias * expm1(q) else q
    }
    fun layer(depth: Float) = (coordinate(depth) - params.x) / params.y
    private fun startAt(depth: Float) = max(0, floor(layer(depth)).toInt() - 1)
    private fun endAt(depth: Float) = min(z, ceil(layer(depth)).toInt() + 1) + 1
    fun start(bounds: FroxelBounds) = startAt(bounds.near)
    fun end(bounds: FroxelBounds) = endAt(bounds.far)

    companion object {
        const val DEFAULT_DEPTH_BIAS = 4f

        /** Keep a per-view working set bounded on high-DPI displays, also with a union buffer and depth. */
        fun dimensions(width: Int, height: Int, quality: VolumeQuality, limit: Int): Pair<Int, Int> {
            require(width > 0 && height > 0 && quality != VolumeQuality.OFF && limit >= quality.slices + EXTRA_LAYERS)
            var tile = maxOf(quality.tileSize, 1 + (maxOf(width, height) - 1) / limit)
            while (true) {
                val nx = (width - 1) / tile + 1
                val ny = (height - 1) / tile + 1
                if (nx.toLong() * ny * (quality.slices + EXTRA_LAYERS) <= MAX_FROXELS) return nx to ny
                tile++
            }
        }
        private const val EXTRA_LAYERS = 2
        private const val MAX_FROXELS = 6 * 1024 * 1024
    }
}

internal data class FroxelBounds(
    val left: Int, val bottom: Int, val right: Int, val top: Int, val near: Float, val far: Float,
) {
    fun union(other: FroxelBounds) = FroxelBounds(
        min(left, other.left), min(bottom, other.bottom), max(right, other.right), max(top, other.top),
        min(near, other.near), max(far, other.far),
    )
}
