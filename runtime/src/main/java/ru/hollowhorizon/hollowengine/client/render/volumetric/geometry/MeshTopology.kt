package ru.hollowhorizon.hollowengine.client.render.volumetric.geometry

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import kotlin.math.ceil

/** Round the reach up to a voxel so small changes of view scale share the same conservative field. */
internal fun fieldPadding(span: Float, shell: Float, resolution: Int): Float {
    if (shell == 0f || span <= 0f || !span.isFinite()) return shell
    val unit = span / resolution
    if (unit <= 0f) return shell
    return maxOf(shell, ceil(shell / unit) * unit)
}

/** Count geometric edges, including across splits at texture seams and hard normals. */
internal fun isClosedMesh(positions: Array<Vec3f>, indices: IntArray?): Boolean {
    val count = indices?.size ?: positions.size
    if (count < 12 || count % 3 != 0) return false
    val unique = Object2IntOpenHashMap<Vec3f>(positions.size)
    val ids = IntArray(positions.size) { i ->
        val p = positions[i]
        if (!p.x.isFinite() || !p.y.isFinite() || !p.z.isFinite()) return false
        val key = if (p.x == 0f || p.y == 0f || p.z == 0f) p + 0f else p
        val id = unique.putIfAbsent(key, i + 1)
        if (id == 0) i + 1 else id
    }
    val edges = Long2IntOpenHashMap(count / 2)
    fun edge(a: Int, b: Int): Boolean {
        val key = (minOf(a, b).toLong() shl 32) or maxOf(a, b).toLong()
        return edges.addTo(key, 1) < 2
    }
    fun id(index: Int) = ids.getOrNull(indices?.get(index) ?: index) ?: 0
    var faces = 0
    for (i in 0 until count step 3) {
        val a = id(i)
        val b = id(i + 1)
        val c = id(i + 2)
        if (a == 0 || b == 0 || c == 0) return false
        if (a == b || b == c || c == a) continue
        if (!edge(a, b) || !edge(b, c) || !edge(c, a)) return false
        faces++
    }
    return faces >= 4 && edges.size * 2 == faces * 3
}

internal data class FieldGrid(val x: Int, val y: Int, val z: Int) {
    val texels = x.toLong() * y * (z + 1)
    val jumpCount = Int.SIZE_BITS - (maxOf(x, y, z) - 1).countLeadingZeroBits()
    val firstJump = 1 shl (jumpCount - 1)

    /** A wide shell must not expand every triangle over the whole grid. */
    fun usePropagation(span: Float, shell: Float) = shell * maxOf(x, y, z) > span + shell * 2f

    companion object {
        /** Dynamic bounds are reduced on the GPU. Static meshes can skip unused slices. */
        fun fit(bounds: Bounds3f?, shell: Float, resolution: Int): FieldGrid {
            require(resolution >= 2 && shell.isFinite() && shell >= 0f)
            if (bounds == null) return FieldGrid(resolution, resolution, resolution)
            val extent = bounds.size + shell * 2f
            val span = maxOf(extent.x, extent.y, extent.z)
            if (span <= 0f) return FieldGrid(2, 2, 2)
            fun axis(size: Float) = ceil(size / span * resolution).toInt().coerceIn(2, resolution)
            return FieldGrid(axis(extent.x), axis(extent.y), axis(extent.z))
        }
    }
}
