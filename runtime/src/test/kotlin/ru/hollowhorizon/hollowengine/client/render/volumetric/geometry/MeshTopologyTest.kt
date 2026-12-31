package ru.hollowhorizon.hollowengine.client.render.volumetric.geometry

import ru.hollowhorizon.hollowengine.client.models.internal.rendering.BuiltInMeshData
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.BuiltInMeshes
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.MeshGeometry
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import kotlin.test.*

class MeshTopologyTest {
    private val points = arrayOf(Vec3f.ZERO, Vec3f(1f, 0f, 0f), Vec3f(0f, 1f, 0f), Vec3f(0f, 0f, 1f))
    private val tetrahedron = intArrayOf(0, 1, 2, 0, 2, 3, 0, 3, 1, 1, 3, 2)

    @Test
    fun builtInMeshesKeepTheirTopologyWhenDisplacementNeedsTheTriangleField() {
        fun closed(geometry: MeshGeometry): Boolean {
            val data = BuiltInMeshes.of(geometry)
            val stride = BuiltInMeshData.FLOATS
            val points = Array(data.vertices.size / stride) { i ->
                val at = i * stride
                Vec3f(data.vertices[at], data.vertices[at + 1], data.vertices[at + 2])
            }
            return isClosedMesh(points, data.indices)
        }
        assertTrue(closed(MeshGeometry.of(BuiltInMeshIds.CUBE)))
        assertFalse(closed(MeshGeometry.of(BuiltInMeshIds.PLANE)))
        for (segments in listOf(3, 7, 24, 128)) {
            assertTrue(closed(MeshGeometry.of(BuiltInMeshIds.SPHERE, segments)))
            assertTrue(closed(MeshGeometry.of(BuiltInMeshIds.CYLINDER, segments, caps = true)))
            assertFalse(closed(MeshGeometry.of(BuiltInMeshIds.CYLINDER, segments, caps = false)))
        }
    }

    @Test
    fun seamsAndIndependentTriangleStreamsShareGeometricEdges() {
        assertTrue(isClosedMesh(points, tetrahedron))
        val corners = Array(tetrahedron.size) { Vec3f(points[tetrahedron[it]]) }
        corners[0] = Vec3f(-0f, 0f, -0f)
        assertTrue(isClosedMesh(corners, null))
        assertTrue(isClosedMesh(corners, IntArray(corners.size) { it }))
        corners[0] = Vec3f(0f, 0f, 0.001f)
        assertFalse(isClosedMesh(corners, null))
    }

    @Test
    fun parityWorksForDisconnectedClosedPartsWithoutRequiringConsistentWinding() {
        val two = points + points.map { it + 2f }
        val both = tetrahedron + tetrahedron.map { it + points.size }
        both[0] = 1
        both[1] = 0
        assertTrue(isClosedMesh(two, both))
        assertFalse(isClosedMesh(two, both.copyOf(both.size - 3)))
    }

    @Test
    fun rejectUnpairedNonManifoldAndInvalidEdges() {
        assertFalse(isClosedMesh(points, intArrayOf(0, 1, 2, 0, 2, 3)))
        assertFalse(isClosedMesh(points, tetrahedron + intArrayOf(0, 1, 2)))
        assertFalse(isClosedMesh(points, tetrahedron.copyOf().apply { set(2, 20) }))
        assertFalse(isClosedMesh(points, tetrahedron.copyOf().apply { set(3, -1) }))
        assertFalse(isClosedMesh(points, tetrahedron + 1))
        assertFalse(isClosedMesh(arrayOf(Vec3f(Float.NaN)) + points, tetrahedron))
        assertTrue(isClosedMesh(points, tetrahedron + intArrayOf(2, 2, 3)))
    }

    @Test
    fun shellPaddingCoversEachSideAndTracksTheLongestAxis() {
        val plane = Bounds3f(Vec3f(-1f, -0.5f, 0f), Vec3f(1f, 0.5f, 0f))
        val grid = FieldGrid.fit(plane, 0.25f, 40)
        assertEquals(FieldGrid(40, 24, 8), grid)
        assertEquals(40L * 24L * 9L, grid.texels)
        assertEquals(2, FieldGrid.fit(plane, 1e-8f, 24).z)
        assertEquals(FieldGrid(40, 40, 40), FieldGrid.fit(null, 0.25f, 40))
        assertTrue(grid.usePropagation(plane.span, 0.25f))
        assertFalse(grid.usePropagation(plane.span, 0.01f))
        assertFailsWith<IllegalArgumentException> { FieldGrid.fit(plane, -0.5f, 24) }
    }

    @Test
    fun smallChangesOfViewScaleReuseConservativePadding() {
        val bound = fieldPadding(4f, 0.23f, 40)
        assertTrue(bound >= 0.23f)
        assertEquals(bound, fieldPadding(4f, 0.230001f, 40))
        assertTrue(fieldPadding(4f, 0.31f, 40) > bound)
        assertEquals(0f, fieldPadding(4f, 0f, 40))
    }

    @Test
    fun jumpFloodCanReachEveryCellWithOddAndEvenPassCounts() {
        for (longest in 2..128) {
            val grid = FieldGrid(2, longest, longest / 2 + 1)
            val jumps = generateSequence(grid.firstJump) { (it / 2).takeIf { size -> size > 0 } }.toList()
            assertTrue(jumps.sum() >= longest - 1)
            assertTrue(jumps.drop(1).sum() < longest - 1)
            assertEquals(jumps.size, grid.jumpCount)
        }
    }
}
