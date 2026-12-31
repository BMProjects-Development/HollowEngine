package ru.hollowhorizon.hollowengine.client.models.internal.extrusion

import ru.hollowhorizon.hollowengine.client.models.internal.extrusion.ExtrusionMesh.Face
import ru.hollowhorizon.hollowengine.common.utils.math.Vec2f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.TreeSet
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * Builds the boundary of the union of rectangular texel prisms on one or more axis-aligned cuboids
 * (including partial-face cuboids with 1..6 sides).
 *
 * Inward prisms overlap at the edges and corners while retaining every contributing face so each exposed
 * surface keeps its own face UV/material. Outward prisms are joined cleanly by edge and corner cells.
 */
internal object CuboidExtrusion {
    private const val AXIS_EPSILON = 1e-5f
    private const val UV_EPSILON = 1e-4f
    private const val VERTEX_KEY_SCALE = 100_000.0
    private const val MAX_GRID_CELLS = 262_144
    private val SIGNS = intArrayOf(-1, 1)

    fun emit(
        faces: List<Face>,
        positions: Array<Vec3f>,
        mask: TexelMask,
        thickness: Float,
        output: ExtrusionVertices,
        vertexBudget: Int,
    ): Boolean {
        if (faces.isEmpty()) return true
        val components = partitionComponents(faces, positions)
        val cuboids = ArrayList<Cuboid>(components.size)
        for (component in components) {
            cuboids += cuboidOf(component, positions) ?: return false
        }

        val grids = ArrayList<Grid>(cuboids.size)
        var texelTests = 0L
        var totalQuads = 0
        val quadBudget = vertexBudget / 4

        for (cuboid in cuboids) {
            val cuts = Array(3) { TreeSet<Float>() }
            val prisms = ArrayList<Prism>()
            for (side in cuboid.sides) {
                val minU = side.uv.minOf(Vec2f::x)
                val maxU = side.uv.maxOf(Vec2f::x)
                val minV = side.uv.minOf(Vec2f::y)
                val maxV = side.uv.maxOf(Vec2f::y)
                val startU = floor(minU).toInt()
                val endU = ceil(maxU).toInt()
                val startV = floor(minV).toInt()
                val endV = ceil(maxV).toInt()
                val columns = endU.toLong() - startU
                val rows = endV.toLong() - startV
                if (columns !in 1L..MAX_GRID_CELLS.toLong() || rows !in 1L..MAX_GRID_CELLS.toLong()) return false
                texelTests += columns * rows
                if (texelTests > MAX_GRID_CELLS) return false

                val rawDisplaced = side.plane + side.sign * thickness
                val displaced = if (thickness < 0f) {
                    rawDisplaced.coerceIn(cuboid.bounds[side.axis][0], cuboid.bounds[side.axis][1])
                } else {
                    rawDisplaced
                }
                for (v in startV until endV) for (u in startU until endU) {
                    if (!mask[u, v]) continue
                    val a = side.position(maxOf(minU, u.toFloat()), maxOf(minV, v.toFloat()))
                    val b = side.position(minOf(maxU, u + 1f), minOf(maxV, v + 1f))
                    val low = FloatArray(3) { axis -> if (axis == side.axis) minOf(side.plane, displaced) else minOf(a[axis], b[axis]) }
                    val high = FloatArray(3) { axis -> if (axis == side.axis) maxOf(side.plane, displaced) else maxOf(a[axis], b[axis]) }
                    if (low.indices.any { low[it] >= high[it] - AXIS_EPSILON }) continue
                    if (prisms.size >= MAX_GRID_CELLS) return false
                    prisms += Prism(side, low, high, Vec2f((u + 0.5f) / mask.width, (v + 0.5f) / mask.height))
                    for (axis in 0..2) {
                        cuts[axis] += low[axis]
                        cuts[axis] += high[axis]
                    }
                }
            }
            if (prisms.isEmpty()) continue

            if (thickness > 0f) {
                for (axis in 0..2) {
                    cuts[axis] += cuboid.bounds[axis][0]
                    cuts[axis] += cuboid.bounds[axis][1]
                }
            }
            val coordinates = Array(3) { axis -> mergeCoordinates(cuts[axis], cuboid.bounds[axis]) }
            var cellCount = 1L
            for (axis in coordinates) {
                val segments = (axis.size - 1).coerceAtLeast(0)
                cellCount *= segments
                if (segments == 0 || cellCount > MAX_GRID_CELLS) return false
            }

            val grid = Grid(coordinates)
            prisms.forEach(grid::fill)
            if (thickness > 0f) grid.joinOutside(cuboid.bounds)
            totalQuads += grid.exposedQuadCount()
            if (totalQuads > quadBudget) return false
            grids += grid
        }

        for (grid in grids) grid.emit(output)
        return true
    }

    private fun partitionComponents(faces: List<Face>, positions: Array<Vec3f>): List<List<Face>> {
        val byVertex = HashMap<VertexKey, MutableList<Int>>()
        faces.forEachIndexed { faceIndex, face ->
            for (corner in face.corners) {
                byVertex.getOrPut(vertexKey(positions[corner]), ::ArrayList) += faceIndex
            }
        }
        val visited = BooleanArray(faces.size)
        val queue = ArrayDeque<Int>()
        val components = ArrayList<List<Face>>()
        for (start in faces.indices) {
            if (visited[start]) continue
            visited[start] = true
            queue += start
            val component = ArrayList<Face>()
            while (queue.isNotEmpty()) {
                val index = queue.removeFirst()
                val face = faces[index]
                component += face
                for (corner in face.corners) {
                    val neighbors = byVertex[vertexKey(positions[corner])] ?: continue
                    for (neighbor in neighbors) {
                        if (!visited[neighbor]) {
                            visited[neighbor] = true
                            queue += neighbor
                        }
                    }
                }
            }
            components += component
        }
        return components
    }

    private fun vertexKey(point: Vec3f): VertexKey = VertexKey(
        (point.x.toDouble() * VERTEX_KEY_SCALE).roundToLong(),
        (point.y.toDouble() * VERTEX_KEY_SCALE).roundToLong(),
        (point.z.toDouble() * VERTEX_KEY_SCALE).roundToLong(),
    )

    private fun cuboidOf(faces: List<Face>, positions: Array<Vec3f>): Cuboid? {
        val groups = faces.groupBy { face ->
            val normal = face.normal
            val axis = (0..2).firstOrNull { abs(normal[it]) >= 1f - AXIS_EPSILON } ?: return null
            if ((0..2).any { it != axis && abs(normal[it]) > AXIS_EPSILON }) return null
            axis to if (normal[axis] > 0f) 1 else -1
        }
        if (groups.isEmpty() || groups.size > 6) return null

        val bounds = Array(3) { axis ->
            var minVal = Float.POSITIVE_INFINITY
            var maxVal = Float.NEGATIVE_INFINITY
            for (face in faces) for (corner in face.corners) {
                val v = positions[corner][axis]
                if (v < minVal) minVal = v
                if (v > maxVal) maxVal = v
            }
            floatArrayOf(minVal, maxVal)
        }
        if (bounds.any { it[0] >= it[1] - AXIS_EPSILON }) return null

        for (face in faces) for (corner in face.corners) {
            val point = positions[corner]
            for (axis in 0..2) {
                if (abs(point[axis] - bounds[axis][0]) > AXIS_EPSILON && abs(point[axis] - bounds[axis][1]) > AXIS_EPSILON) {
                    return null
                }
            }
        }

        val sides = groups.map { (orientation, triangles) ->
            val (axis, sign) = orientation
            val plane = bounds[axis][if (sign < 0) 0 else 1]
            Side.create(axis, sign, triangles, positions, plane, bounds) ?: return null
        }
        return Cuboid(sides, bounds)
    }

    private fun mergeCoordinates(raw: TreeSet<Float>, bounds: FloatArray): FloatArray {
        if (raw.isEmpty()) return floatArrayOf()
        val merged = ArrayList<Float>(raw.size)
        for (value in raw) {
            val snapped = when {
                abs(value - bounds[0]) <= AXIS_EPSILON -> bounds[0]
                abs(value - bounds[1]) <= AXIS_EPSILON -> bounds[1]
                else -> value
            }
            if (merged.isEmpty() || abs(snapped - merged.last()) > AXIS_EPSILON) {
                merged += snapped
            } else if (snapped == bounds[0] || snapped == bounds[1]) {
                merged[merged.lastIndex] = snapped
            }
        }
        return merged.toFloatArray()
    }

    private data class VertexKey(val x: Long, val y: Long, val z: Long)

    private class Cuboid(val sides: List<Side>, val bounds: Array<FloatArray>)

    private class Side(
        val axis: Int,
        val sign: Int,
        val plane: Float,
        val uv: List<Vec2f>,
        private val triangles: List<Face>,
        private val u: Mapping,
        private val v: Mapping,
    ) {
        fun position(u: Float, v: Float): FloatArray = FloatArray(3).also {
            it[axis] = plane
            it[this.u.axis] = this.u.position(u)
            it[this.v.axis] = this.v.position(v)
        }

        fun sample(point: Vec3f): Pair<Face, Vec3f> {
            val pointUv = Vec2f(u.texel(point[u.axis]), v.texel(point[v.axis]))
            val first = triangles.first()
            val weights = first.weightsAt(pointUv)
            if (minOf(weights.x, weights.y, weights.z) >= -UV_EPSILON) return first to weights
            val second = triangles.last()
            return second to second.weightsAt(pointUv)
        }

        companion object {
            fun create(
                axis: Int,
                sign: Int,
                triangles: List<Face>,
                positions: Array<Vec3f>,
                plane: Float,
                bounds: Array<FloatArray>,
            ): Side? {
                if (triangles.size != 2) return null
                val distinct = ArrayList<Pair<Vec2f, Vec3f>>(4)
                val triCorners = Array(2) { IntArray(3) }

                for (triIndex in 0..1) {
                    val face = triangles[triIndex]
                    for (i in 0..2) {
                        val uv = face.uv[i]
                        val point = positions[face.corners[i]]
                        if (abs(point[axis] - plane) > AXIS_EPSILON) return null
                        val match = distinct.indexOfFirst { (existingUv, _) ->
                            abs(existingUv.x - uv.x) <= UV_EPSILON && abs(existingUv.y - uv.y) <= UV_EPSILON
                        }
                        if (match >= 0) {
                            val existingPoint = distinct[match].second
                            if ((0..2).any { abs(existingPoint[it] - point[it]) > AXIS_EPSILON }) return null
                            triCorners[triIndex][i] = match
                        } else {
                            distinct += uv to point
                            if (distinct.size > 4) return null
                            triCorners[triIndex][i] = distinct.lastIndex
                        }
                    }
                    if (triCorners[triIndex].toSet().size != 3) return null
                }
                if (distinct.size != 4) return null

                val shared = triCorners[0].filter { it in triCorners[1] }
                if (shared.size != 2) return null
                val sharedUvA = distinct[shared[0]].first
                val sharedUvB = distinct[shared[1]].first
                if (abs(sharedUvA.x - sharedUvB.x) <= UV_EPSILON || abs(sharedUvA.y - sharedUvB.y) <= UV_EPSILON) return null

                val uMin = distinct.minOf { it.first.x }
                val uMax = distinct.maxOf { it.first.x }
                val vMin = distinct.minOf { it.first.y }
                val vMax = distinct.maxOf { it.first.y }
                if (uMax - uMin <= UV_EPSILON || vMax - vMin <= UV_EPSILON) return null

                fun cornerAt(targetU: Float, targetV: Float): Vec3f? = distinct.firstOrNull { (uv, _) ->
                    abs(uv.x - targetU) <= UV_EPSILON && abs(uv.y - targetV) <= UV_EPSILON
                }?.second

                val origin = cornerAt(uMin, vMin) ?: return null
                val uEnd = cornerAt(uMax, vMin) ?: return null
                val vEnd = cornerAt(uMin, vMax) ?: return null
                val opposite = cornerAt(uMax, vMax) ?: return null

                val uAxis = (0..2).singleOrNull { abs(uEnd[it] - origin[it]) > AXIS_EPSILON } ?: return null
                val vAxis = (0..2).singleOrNull { abs(vEnd[it] - origin[it]) > AXIS_EPSILON } ?: return null
                if (uAxis == vAxis || uAxis == axis || vAxis == axis) return null
                if (abs(opposite[uAxis] - uEnd[uAxis]) > AXIS_EPSILON || abs(opposite[vAxis] - vEnd[vAxis]) > AXIS_EPSILON) return null

                val u = Mapping(uAxis, snap(origin[uAxis], bounds[uAxis]), snap(uEnd[uAxis], bounds[uAxis]), uMin, uMax)
                val v = Mapping(vAxis, snap(origin[vAxis], bounds[vAxis]), snap(vEnd[vAxis], bounds[vAxis]), vMin, vMax)
                return Side(axis, sign, plane, distinct.map { it.first }, triangles, u, v)
            }

            private fun snap(value: Float, axisBounds: FloatArray): Float = when {
                abs(value - axisBounds[0]) <= AXIS_EPSILON -> axisBounds[0]
                abs(value - axisBounds[1]) <= AXIS_EPSILON -> axisBounds[1]
                else -> value
            }
        }
    }

    private class Mapping(val axis: Int, start: Float, end: Float, first: Float, last: Float) {
        private val min = minOf(start, end).toDouble()
        private val max = maxOf(start, end).toDouble()
        private val atMin = if (start < end) first.toDouble() else last.toDouble()
        private val atMax = if (start < end) last.toDouble() else first.toDouble()

        fun position(texel: Float): Float = (min + (max - min) * ((texel - atMin) / (atMax - atMin))).toFloat()
        fun texel(position: Float): Float = (atMin + (atMax - atMin) * ((position - min) / (max - min))).toFloat()
    }

    private class Prism(val side: Side, val low: FloatArray, val high: FloatArray, val uv: Vec2f) {
        fun sample(point: Vec3f): Pair<Face, Vec3f> = side.sample(Vec3f(
            point.x.coerceIn(low[0], high[0]),
            point.y.coerceIn(low[1], high[1]),
            point.z.coerceIn(low[2], high[2]),
        ))
    }

    private class Grid(private val coordinates: Array<FloatArray>) {
        private val sizes = IntArray(3) { coordinates[it].size - 1 }
        private val stride = intArrayOf(1, sizes[0], sizes[0] * sizes[1])
        private val cells = arrayOfNulls<Prism>(sizes.reduce(Int::times))
        private val joins = HashMap<Int, MutableList<Prism>>()

        fun fill(prism: Prism) {
            val low = IntArray(3) { coordinates[it].nearestIndex(prism.low[it]) }
            val high = IntArray(3) { coordinates[it].nearestIndex(prism.high[it]) }
            if ((0..2).any { low[it] >= high[it] }) return
            for (z in low[2] until high[2]) for (y in low[1] until high[1]) for (x in low[0] until high[0]) {
                val i = x + y * stride[1] + z * stride[2]
                val existing = cells[i]
                if (existing == null) {
                    cells[i] = prism
                } else if (existing !== prism) {
                    val list = joins.getOrPut(i) { arrayListOf(existing) }
                    if (prism !in list) list += prism
                }
            }
        }

        fun joinOutside(bounds: Array<FloatArray>) {
            val inside = Array(3) { axis ->
                coordinates[axis].nearestIndex(bounds[axis][0]) until coordinates[axis].nearestIndex(bounds[axis][1])
            }
            if (inside.any { it.isEmpty() }) return
            for (i in cells.indices) {
                if (cells[i] != null) continue
                val cell = location(i)
                val outside = (0..2).filter { cell[it] !in inside[it] }
                if (outside.size < 2) continue
                val towardBox = IntArray(3) { axis ->
                    when {
                        cell[axis] < inside[axis].first -> stride[axis]
                        cell[axis] > inside[axis].last -> -stride[axis]
                        else -> 0
                    }
                }
                val total = towardBox.sum()
                val touching = outside.mapNotNull { axis -> cells.getOrNull(i + total - towardBox[axis]) }
                if (touching.size == outside.size) {
                    cells[i] = touching.first()
                    joins[i] = touching.toMutableList()
                }
            }
        }

        fun exposedQuadCount(): Int {
            var quads = 0
            for (i in cells.indices) {
                if (cells[i] == null) continue
                val cell = location(i)
                for (axis in 0..2) for (sign in SIGNS) {
                    if (exposed(i, cell, axis, sign)) quads++
                }
            }
            return quads
        }

        fun emit(output: ExtrusionVertices) {
            for (i in cells.indices) {
                val prism = cells[i] ?: continue
                val cell = location(i)
                for (axis in 0..2) for (sign in SIGNS) {
                    if (!exposed(i, cell, axis, sign)) continue
                    val points = corners(cell, axis, sign)
                    val candidates = joins[i]
                    val materialSource = candidates?.firstOrNull { it.side.axis == axis && it.side.sign == sign }
                        ?: candidates?.firstOrNull { it.side.axis == axis && it.side.sign == -sign }
                        ?: prism
                    output.quad(points, materialSource.uv, AXES[axis] * sign.toFloat(), materialSource::sample)
                }
            }
        }

        private fun location(index: Int): IntArray = IntArray(3) { index / stride[it] % sizes[it] }

        private fun exposed(index: Int, cell: IntArray, axis: Int, sign: Int): Boolean =
            cell[axis] + sign !in 0 until sizes[axis] || cells[index + sign * stride[axis]] == null

        private fun corners(cell: IntArray, axis: Int, sign: Int): List<Vec3f> {
            val u = (axis + 1) % 3
            val v = (axis + 2) % 3
            val base = FloatArray(3) { coordinates[it][cell[it]] }
            if (sign > 0) base[axis] = coordinates[axis][cell[axis] + 1]
            val a = Vec3f(base[0], base[1], base[2])
            base[u] = coordinates[u][cell[u] + 1]
            val b = Vec3f(base[0], base[1], base[2])
            base[v] = coordinates[v][cell[v] + 1]
            val c = Vec3f(base[0], base[1], base[2])
            base[u] = coordinates[u][cell[u]]
            val d = Vec3f(base[0], base[1], base[2])
            return if (sign > 0) listOf(a, b, c, d) else listOf(a, d, c, b)
        }
    }

    private fun FloatArray.nearestIndex(value: Float): Int {
        val idx = binarySearch(value)
        if (idx >= 0) return idx
        val insertion = -(idx + 1)
        return when {
            insertion <= 0 -> 0
            insertion >= size -> lastIndex
            abs(this[insertion] - value) < abs(this[insertion - 1] - value) -> insertion
            else -> insertion - 1
        }
    }

    private val AXES = listOf(Vec3f.X_AXIS, Vec3f.Y_AXIS, Vec3f.Z_AXIS)

    private operator fun Vec3f.get(axis: Int): Float = when (axis) {
        0 -> x
        1 -> y
        else -> z
    }
}
