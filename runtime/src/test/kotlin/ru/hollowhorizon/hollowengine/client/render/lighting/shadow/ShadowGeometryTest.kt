package ru.hollowhorizon.hollowengine.client.render.lighting.shadow

import net.minecraft.core.SectionPos
import net.minecraft.world.phys.Vec3
import org.joml.Vector3f
import kotlin.test.*

class ShadowGeometryTest {
    private val window = ShadowWindow.around(0.0, 0.0, 5, -4, 20)

    private fun sections(
        origin: Vec3, range: Float, area: ShadowWindow = window, previous: ShadowWindow = ShadowWindow.EMPTY,
    ) = buildSet {
        ShadowGeometry.sections(origin, range, area, previous) { key, x, y, z ->
            assertTrue(add(key), "Duplicate section ${SectionPos.of(key)}")
            assertEquals((SectionPos.sectionToBlockCoord(SectionPos.x(key)) - origin.x).toFloat(), x)
            assertEquals((SectionPos.sectionToBlockCoord(SectionPos.y(key)) - origin.y).toFloat(), y)
            assertEquals((SectionPos.sectionToBlockCoord(SectionPos.z(key)) - origin.z).toFloat(), z)
        }
    }

    @Test
    fun extremeRadiusVisitsOnlyTheCameraWindowAndValidHeight() {
        val area = ShadowWindow.around(-0.01, -16.01, 1, -1, 2)
        val expected = buildSet {
            for (x in -2..0) for (z in -3..-1) for (y in -1..1) add(SectionPos.asLong(x, y, z))
        }
        assertEquals(expected, sections(Vec3.ZERO, Float.MAX_VALUE, area))
        assertTrue(sections(Vec3(1_000.0, 0.0, 0.0), 8f, area).isEmpty())
        assertTrue(sections(Vec3(0.0, -40.0, -32.0), 8f, area).isEmpty())
    }

    @Test
    fun sphereExcludesTangentSectionsAndAddsFaceEdgeAndCornerNeighborsAtTheirDistances() {
        val origin = Vec3(-8.0, -8.0, -8.0)
        assertEquals(setOf(SectionPos.asLong(-1, -1, -1)), sections(origin, 8f))
        assertEquals(7, sections(origin, 9f).size)
        assertEquals(19, sections(origin, 12f).size)
        assertEquals(27, sections(origin, 14f).size)
        assertEquals(8, sections(Vec3.ZERO, 1f).size)
    }

    @Test
    fun blockEntityColumnsMatchTerrainSectionsEvenAboveTheHeightLimit() {
        val window = ShadowWindow.around(-8.0, 0.0, 3, -1, 2)
        for (height in listOf(0.0, 32.0, 48.0, 55.0, 56.0)) {
            val origin = Vec3(-8.0, height, 8.0)
            val expected = sections(origin, 24f, window).map { SectionPos.x(it) to SectionPos.z(it) }.toSet()
            val actual = mutableSetOf<Pair<Int, Int>>()
            ShadowGeometry.columns(origin, 24f, window.clip(origin, 24f)) { x, z, _, _, _, _ ->
                assertTrue(actual.add(x to z))
            }
            assertEquals(expected, actual)
        }
    }

    @Test
    fun shiftedWindowAddsOnlyNewSectionsAndLeavesInteriorLightsAlone() {
        val origin = Vec3(-8.0, 8.0, 8.0)
        val start = ShadowWindow.around(-0.5, 0.5, 2, -2, 4)
        val moved = ShadowWindow.around(0.5, -0.5, 2, -2, 4)
        val raised = ShadowWindow.around(0.5, -0.5, 2, -1, 5)
        assertEquals(start.clip(origin, 5f), moved.clip(origin, 5f))
        assertTrue(sections(origin, 5f, moved, start).isEmpty())
        for ((from, to) in listOf(start to moved, moved to raised, raised to start)) {
            val before = sections(origin, 42f, from)
            val after = sections(origin, 42f, to)
            assertEquals(after - before, sections(origin, 42f, to, from.clip(origin, 42f)))
        }
    }

    @Test
    fun pointLightAssignsEachSectionToEveryOverlappingFaceAndKeepsCleanFacesCached() {
        val origin = Vec3(8.0, 8.0, 8.0)
        val faces = ShadowGeometry.project(origin, 64f, Vector3f(), -1f, 256)
        ShadowGeometry.sections(origin, 64f, window) { key, x, y, z ->
            faces.forEach { it.include(key, x, y, z) }
        }
        fun mask(x: Int, y: Int, z: Int) = faces.indices.filter { faces[it].sections.contains(SectionPos.asLong(x, y, z)) }
        assertEquals((0..5).toList(), mask(0, 0, 0))
        assertEquals(listOf(0), mask(2, 0, 0))
        assertEquals(listOf(1), mask(-2, 0, 0))
        assertEquals(listOf(2), mask(0, 2, 0))
        assertEquals(listOf(3), mask(0, -2, 0))
        assertEquals(listOf(4), mask(0, 0, 2))
        assertEquals(listOf(5), mask(0, 0, -2))
        assertEquals(listOf(0, 2), mask(2, 2, 0))
        val shifted = ShadowWindow.around(-24.0, 8.0, 5, -4, 20)
        val removed = mutableSetOf<Long>()
        faces.forEach {
            it.dirty = false
            it.retain(shifted) { key -> removed.add(key) }
        }
        assertTrue(SectionPos.asLong(4, 0, 0) in removed)
        assertTrue(mask(4, 0, 0).isEmpty())
        assertTrue(faces[0].dirty)
        assertFalse(faces[1].dirty)
        assertEquals(listOf(1), mask(-2, 0, 0))
    }

    @Test
    fun spotUsesOnePerspectiveUnlessItsConeNeedsACube() {
        val origin = Vec3(8.0, 8.0, 8.0)
        val axis = Vector3f(0f, 0f, -1f)
        val spot = ShadowGeometry.project(origin, 64f, axis, 0.95f, 256).single()
        ShadowGeometry.sections(origin, 64f, window) { key, x, y, z -> spot.include(key, x, y, z) }
        assertTrue(spot.sections.contains(SectionPos.asLong(0, 0, -2)))
        assertFalse(spot.sections.contains(SectionPos.asLong(0, 0, 2)))
        assertFalse(spot.sections.contains(SectionPos.asLong(2, 0, 0)))
        assertTrue(ShadowGeometry.project(origin, 64f, axis, 0f, 256).all { it.matrix.isFinite })
    }
}
