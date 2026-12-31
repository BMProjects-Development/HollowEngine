package ru.hollowhorizon.hollowengine.client.render.lighting.shadow

import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Vector3d
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.render.lighting.*
import ru.hollowhorizon.hollowengine.common.config.LocalShadowQuality
import ru.hollowhorizon.hollowengine.common.scene.LightShadows
import ru.hollowhorizon.hollowengine.common.scene.PointLight
import ru.hollowhorizon.hollowengine.common.utils.Color
import java.nio.FloatBuffer
import kotlin.random.Random
import kotlin.test.*

class ShadowAtlasTest {
    @Test
    fun aDynamicLightCannotOccupyTheRemainingStaticBudget() {
        val atlas = ShadowAtlas()
        val dynamic = assertNotNull(atlas.allocate(512, overlay = true))
        assertNull(atlas.allocate(128, overlay = true))
        val retained = List(3) { assertNotNull(atlas.allocate(512)) }
        assertNull(atlas.allocate(128))
        dynamic.release()
        assertNotNull(atlas.allocate(512, overlay = true)).release()
        retained.forEach(ShadowTile::release)
        atlas.resize(2)
        assertEquals(2, atlas.limit)
    }

    @Test
    fun pageGrowthAndFragmentationNeverOverlapRetainedFaces() {
        val pages = ShadowPages(1024, 128, 3)
        val used = BooleanArray(pages.capacity)
        val allocations = mutableMapOf<Int, Int>()
        val rng = Random(42)
        repeat(3000) {
            if (allocations.isNotEmpty() && rng.nextInt(5) < 2) {
                val slot = allocations.keys.random(rng)
                val size = allocations.remove(slot)!!
                pages.free(slot, size)
                for (y in 0 until size / 128) for (x in 0 until size / 128) used[slot + y * 8 + x] = false
            } else {
                val size = 128 shl rng.nextInt(3)
                val slot = pages.allocate(size)
                if (slot < 0) return@repeat
                assertEquals(0, pages.x(slot) % size)
                assertEquals(0, pages.y(slot) % size)
                assertTrue(pages.layer(slot) in 0..2)
                for (y in 0 until size / 128) for (x in 0 until size / 128) {
                    val cell = slot + y * 8 + x
                    assertFalse(used[cell])
                    used[cell] = true
                }
                allocations[slot] = size
            }
            assertEquals(used.count { it }, pages.used)
        }
        allocations.forEach(pages::free)
        assertEquals(0, pages.used)
        repeat(3) { assertEquals(it * 64, pages.allocate(1024)) }
        assertEquals(-1, pages.allocate(128))
    }

    private fun light(x: Float, spot: Boolean): SceneLight {
        val source = PointLight(shadows = LightShadows(enabled = true, color = Color(1f, 0f, 0f, 0.5f)))
        val request = ShadowRequest(ShadowKey(source, null, 0L), source.shadows, Vec3(x.toDouble(), 0.0, 0.0), 8f)
        request.resolution = 128
        val light = SceneLight(Vector3f(x, 0f, 0f), Vector3f(0f, 0f, -1f), Vector3f(1f), 1f, 8f, 1f, if (spot) 0.8f else -1f)
        light.shadow = request
        val atlas = ShadowAtlas()
        request.map = ShadowMap(request, light, 128).apply {
            faces.forEach { it.base = atlas.allocate(128) }
        }
        return light
    }

    @Test
    fun qualityCapsNearbyMapsWithoutForcingFullSizeForDistantLights() {
        for (quality in LocalShadowQuality.entries.filterNot { it == LocalShadowQuality.OFF }) {
            val atlas = ShadowAtlas()
            atlas.resize(quality.atlasMiB / ShadowAtlas.PAGE_MIB)
            val cache = ShadowCache(atlas)
            val lights = listOf(light(1f, false), light(128f, true))
            val queue = ShadowScheduler().schedule(lights, cache, 512f, 1L, quality.maxResolution)
            assertEquals(listOf(quality.maxResolution, ShadowAtlas.MIN_SIZE), queue.map { it.resolution })
            assertTrue(queue.all { cache.replace(it, lights[it.lightIndex]) != null })
            cache.clear()
        }
    }

    @Test
    fun cachedProjectionSurvivesOnlySmallMotionDuringAnUpdateInterval() {
        val light = light(1f, true)
        val request = checkNotNull(light.shadow)
        val map = checkNotNull(request.map)
        fun moved(x: Double) = ShadowRequest(request.key, request.settings, Vec3(x, 0.0, 0.0), request.range)
        assertTrue(map.canSample(moved(1.05), light))
        assertFalse(map.canSample(moved(2.0), light))
        light.set(light.position, Vector3f(1f, 0f, 0f), light.color, 1f, 8f, 1f, 0.8f)
        assertFalse(map.canSample(request, light))
    }

    @Test
    fun shadowPrefixFitsTheTextureLimitWithoutDroppingUnshadowedLights() {
        val first = light(1f, false)
        val spot = light(2f, true)
        val last = light(3f, false)
        first.shadow = null
        val all = listOf(first, spot, last)
        val records = ShadowRecords()
        assertEquals(listOf(spot, first, last), records.order(all, ShadowRecords.STRIDE))
        assertEquals(1, records.count)
        assertEquals(all, records.order(all, 1))
        assertEquals(0, records.count)
        assertEquals(listOf(spot, last, first), records.order(all, 100))
        val data = FloatBuffer.allocate(2 * ShadowRecords.STRIDE * 4)
        val frame = SceneLightFrame(Vector3d(1.0, 0.0, 0.0), 1, Matrix4f(), Matrix4f(), all,
            null, false, ClusterDebug.OFF, 0, ClusteredLightBuffers(), LocalShadowQuality.NORMAL)
        records.write(frame, data)
        assertEquals(data.capacity(), data.position())
        assertEquals(1f, data[0])
        assertEquals(2f, data[ShadowRecords.STRIDE * 4])
        assertEquals(1f, data[4])
        assertEquals(0.5f, data[5])
        assertEquals(1f, data[9])
        assertEquals(6f, data[ShadowRecords.STRIDE * 4 + 9])
    }
}
