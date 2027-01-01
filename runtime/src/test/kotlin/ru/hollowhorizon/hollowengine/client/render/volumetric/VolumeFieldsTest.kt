package ru.hollowhorizon.hollowengine.client.render.volumetric

import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.common.config.VolumeQuality
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VolumeFieldsTest {
    @Test
    fun `view rotation roundoff does not double a texture dimension`() {
        val expected = BakeSize.fit(Vector3f(16f, 4f, 8f), VolumeQuality.DETAILED)
        for (error in listOf(-0.00001f, 0.00001f)) {
            val size = BakeSize.fit(Vector3f(16f + error, 4f - error, 8f - error), VolumeQuality.DETAILED)
            assertEquals(expected, size)
        }
    }

    @Test
    fun `animated fields amortize a full bake only for sufficiently many samples`() {
        val size = BakeSize(32, 32, 16)
        val small = FroxelBounds(8, 8, 12, 12, 40f, 48f)
        val close = FroxelBounds(8, 8, 80, 80, 1f, 9f)
        assertFalse(size.worthRefreshing(small, true))
        assertTrue(size.worthRefreshing(close, false))
        val mid = FroxelBounds(8, 8, 28, 28, 12f, 20f)
        assertFalse(size.worthRefreshing(mid, false))
        assertTrue(size.worthRefreshing(mid, true))
        val crossover = FroxelBounds(8, 8, 32, 32, 12f, 20f)
        assertFalse(size.worthRefreshing(crossover, false))
        assertTrue(size.worthRefreshing(crossover, false, resident = true))
        assertFalse(size.worthRefreshing(small, false, resident = true))
    }

    @Test
    fun `local mip grids remain aligned and fit the quality and memory budget`() {
        for (quality in VolumeQuality.entries.filterNot { it == VolumeQuality.OFF }) {
            for (scale in listOf(Vector3f(0.1f), Vector3f(12f, 4f, 20f), Vector3f(100f, 1f, 12f))) {
                val size = BakeSize.fit(scale, quality)
                for (n in listOf(size.x, size.y, size.z)) {
                    assertTrue(n in 2..quality.fieldSize)
                    assertEquals(0, n and (n - 1))
                }
                var cost = 0L
                var w = size.x
                var h = size.y
                var d = size.z
                while (true) {
                    cost += w * h * d * 16L
                    if (maxOf(w, h, d) == 1) break
                    w = maxOf(1, w / 2)
                    h = maxOf(1, h / 2)
                    d = maxOf(1, d / 2)
                }
                assertTrue(cost + size.x * size.y * size.z / 2 <= size.bytes)
            }
        }
    }

    @Test
    fun `the light lattice contains both interpolation neighbors including across negative coordinates`() {
        for (center in listOf(-29999990.25, -16.01, -0.5, 0.0, 7.999, 30000000.0)) {
            for (radius in listOf(0.01f, 4f, 15f, 28.7f, 113f, 512f)) {
                val region = LightRegion.cover(center, 0.0, 0.0, radius, 0.5f, 1f)
                with(region) {
                    assertTrue(w <= LightRegion.LIMIT)
                    assertTrue(x + 0.5 <= center - radius)
                    assertTrue(x + (w - 1) * step + 0.5 >= center + radius)
                    assertEquals(0, x % step)
                }
            }
        }
    }

    @Test
    fun `light changes affect only intersecting sections`() {
        val region = LightRegion.cover(-16.0, 48.0, 8.0, 1f, 1f, 1f)
        assertEquals(LightRegion(-24, 40, 0, 8, 8, 16, 1), region.affected(-2, 2, 0))
        assertEquals(LightRegion(-16, 48, 0, 8, 8, 16, 1), region.affected(-1, 3, 0))
        assertNull(region.affected(-1, 4, 0))
        assertNull(region.affected(-1, 3, -1))
        assertNull(region.affected(0, 3, 0))
    }

    @Test
    fun `light sampling keeps its stride under rotation and ignores gaps on a sparse grid`() {
        val expected = LightRegion.cover(0.0, 0.0, 0.0, 15f, 1f, 1f)
        assertEquals(1, expected.step)
        for (error in listOf(-0.00001f, 0.00001f)) {
            assertEquals(expected, LightRegion.cover(error.toDouble(), 0.0, 0.0, 15f + error, 1f, 1f))
        }
        val sparse = LightRegion(-64, 0, 0, 4, 4, 4, 32)
        assertNull(sparse.affected(-3, 0, 0))
        assertEquals(LightRegion(-32, 0, 0, 1, 1, 1, 32), sparse.affected(-2, 0, 0))
    }

    @Test
    fun `overcommitted light caches keep the current working set and coalesce partial updates`() {
        val a = LightRegion(-16, 0, 0, 48, 32, 16, 1)
        val b = a.copy(x = 48)
        val c = a.copy(x = 112)
        for ((slots, budget) in listOf(2 to a.bytes * 3, 3 to a.bytes * 2)) {
            var created = 0
            val released = mutableListOf<Int>()
            val cache = LightRegionCache(slots, budget, { ++created }, { released.add(it) })
            for (frame in 1L..4L) {
                assertEquals(1, cache.acquire(a, frame)?.texture)
                assertEquals(2, cache.acquire(b, frame)?.texture)
                assertNull(cache.acquire(c, frame))
            }
            assertTrue(released.isEmpty())
            val entry = assertNotNull(cache.acquire(a, 5))
            entry.dirty = null
            cache.invalidate(-1, 1, 0)
            cache.invalidate(0, 1, 0)
            assertEquals(LightRegion(-16, 16, 0, 32, 16, 16, 1), entry.dirty)
            assertEquals(3, cache.acquire(c, 5)?.texture)
            assertEquals(listOf(2), released)
            cache.clear()
            assertEquals(0, cache.bytes)
            assertEquals(listOf(2, 1, 3), released)
        }
    }
}
