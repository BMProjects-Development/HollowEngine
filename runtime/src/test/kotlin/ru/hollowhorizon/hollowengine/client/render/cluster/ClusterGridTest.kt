package ru.hollowhorizon.hollowengine.client.render.cluster

import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector3f
import org.joml.Vector3fc
import org.joml.Vector4f
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLight
import kotlin.math.log2
import kotlin.random.Random
import kotlin.test.*

class ClusterGridTest {
    private val grid = ClusterGrid()
    private val identity = Matrix4f()

    @Test
    fun litPositionsAlwaysFindTheirLightAcrossProjectionsAndViewTransforms() {
        val camera = Matrix4f().rotateY(0.7f).rotateX(-0.2f).translate(0.25f, 0f, -0.5f)
        val projections = listOf(
            Matrix4f().perspective(1.3f, 1.8f, 0.05f, 512f),
            Matrix4f().frustum(-0.08f, 0.17f, -0.11f, 0.08f, 0.1f, 128f),
            Matrix4f().perspective(0.9f, 1.2f, 0.5f, Float.POSITIVE_INFINITY),
            Matrix4f().perspective(1f, 2f, 0.1f, 200f).m01(0.2f),
            Matrix4f().ortho(-8f, 12f, -5f, 3f, 0.1f, 16f),
            Matrix4f().ortho(5f, -4f, 4f, -3f, -8f, 128f),
        )
        val random = Random(859)
        for (projection in projections) {
            val inverse = Matrix4f(projection).invert()
            val inverseView = Matrix4f(camera).invert()
            val receivers = List(480) { index ->
                val x = if (index % 8 == 0) 0f else random.nextDouble(-1.0, 1.0).toFloat()
                val y = if (index % 8 == 1) 0f else random.nextDouble(-1.0, 1.0).toFloat()
                val z = when (index % 7) {
                    0 -> -0.999f
                    1 -> 0.999f
                    else -> random.nextDouble(-1.0, 1.0).toFloat()
                }
                inverse.transformProject(Vector3f(x, y, z))
            }
            val sources = receivers.mapIndexed { i, point ->
                val radius = random.nextDouble(0.02, 5.0).toFloat()
                val axis = Vector3f(random.nextFloat() - 0.5f, random.nextFloat() - 0.5f, random.nextFloat() - 0.5f)
                    .normalize()
                val origin = inverseView.transformPosition(Vector3f(point).fma(-radius * 0.999f, axis))
                if (i % 2 == 0) light(origin, radius)
                else light(origin, radius, inverseView.transformDirection(axis), 0.99f)
            }
            grid.build(projection, 2029, 1079, camera, sources, 1 shl 22)
            receivers.forEachIndexed { index, point ->
                assertTrue(index in indices(projection, point), "Missing light $index at $point in $projection")
            }
        }
    }

    @Test
    fun spotSectorExcludesOppositeCellsAndLargeLightsAreCountedOnce() {
        val projection = Matrix4f().ortho(-6f, 6f, -6f, 6f, 0f, 24f)
        val origin = Vector3f(0f, 0f, -12f)
        val lights = listOf(
            light(origin, 6f, Vector3f(1f, 0f, 0f), 0.98f),
            light(origin, 6f),
            light(origin, 100f),
            light(Vector3f(-30f, 0f, -12f), 1f),
        )
        grid.build(projection, 384, 384, identity, lights, 1 shl 16)
        assertEquals(1, grid.globalCount)
        assertEquals(listOf(0, 1, 2), indices(projection, Vector3f(4f, 0f, -12f)))
        assertEquals(listOf(1, 2), indices(projection, Vector3f(-4f, 0f, -12f)))
        assertEquals(listOf(2), indices(projection, Vector3f(0f, 0f, -1f)))
        assertEquals(3, grid.peakCount)
    }

    @Test
    fun thousandsOfLocalLightsStayLocalEvenWhenTheBufferHasToShrink() {
        val projection = Matrix4f().ortho(0f, 100f, 0f, 50f, 0f, 24f)
        val lights = List(5000) { i -> light(Vector3f(i % 100 + 0.5f, i / 100 + 0.5f, -7.5f), 0.2f) }
        grid.build(projection, 6400, 3200, identity, lights, 1 shl 18)
        assertEquals(5000, grid.indexCount)
        assertEquals(1, grid.peakCount)
        lights.forEachIndexed { index, source ->
            assertEquals(listOf(index), indices(projection, source.position))
        }

        grid.build(projection, 6400, 3200, identity, lights, 8192)
        assertTrue(grid.buffer.remaining() <= 8192)
        assertTrue(grid.peakCount < lights.size)
        lights.forEachIndexed { index, source ->
            assertTrue(index in indices(projection, source.position))
        }
    }

    @Test
    fun equalCountsShareStorageOnlyWhenTheIdsAreIdentical() {
        val rows = ClusterRows()
        rows.reset(8, 22)
        assertTrue(rows.append(1, 4, 0))
        assertTrue(rows.append(4, 5, 0))
        assertTrue(rows.append(2, 4, 1))
        assertTrue(rows.append(4, 5, 2))
        assertTrue(rows.global(3))
        assertTrue(rows.pack(8))
        val data = rows.buffer
        assertEquals(22, data.remaining())
        assertEquals(7L, rows.localReferences)
        assertEquals(6, rows.indexCount)
        assertEquals(data[2 * 2], data[3 * 2])
        fun ids(cell: Int): List<Int> = List(data[cell * 2 + 1]) { data[data[cell * 2] + it] }
        assertEquals(emptyList(), ids(0))
        assertEquals(listOf(0), ids(1))
        assertEquals(listOf(0, 1), ids(3))
        assertEquals(listOf(0, 2), ids(4))
        assertEquals(emptyList(), ids(5))
        assertEquals(3, data[rows.globalOffset])
    }

    @Test
    fun overlappingLightsRetainStableOrderAndNoIdsSurviveAnEmptyFrame() {
        val projection = Matrix4f().perspective(1.1f, 1.5f, 0.025f, 256f)
        val camera = Vector3f()
        val point = Vector3f(0.01f, 0f, -0.03f)
        val lights = List(300) { light(camera, 3f) }
        for (limit in listOf(1 shl 22, 16_384, 302)) {
            grid.build(projection, 2560, 1440, identity, lights, limit)
            assertEquals(lights.indices.toList(), indices(projection, point))
            assertEquals(300, grid.peakCount)
            assertTrue(grid.buffer.remaining() <= limit)
            assertEquals(grid.clusterCount * 2 + grid.indexCount, grid.buffer.remaining())
        }
        grid.build(projection, 2560, 1440, identity, emptyList(), 16_384)
        assertEquals(0, grid.peakCount)
        assertEquals(emptyList(), indices(projection, point))
    }

    private fun light(position: Vector3fc, range: Float, direction: Vector3fc = Vector3f(), cosine: Float = -1f) =
        SceneLight(position, direction, Vector3f(1f), 1f, range, cosine, cosine)

    /** Read the same header and index texels the fragment stage consumes. */
    private fun indices(projection: Matrix4fc, point: Vector3fc): List<Int> = with(grid) {
        val clip = projection.transform(Vector4f(point, 1f))
        val x = ((clip.x / clip.w * 0.5f + 0.5f) * nx).toInt().coerceIn(0, nx - 1)
        val y = ((clip.y / clip.w * 0.5f + 0.5f) * ny).toInt().coerceIn(0, ny - 1)
        val depth = if (logarithmic) log2(maxOf(1e-30f, -point.z())) else -point.z()
        val z = (depth * zScale + zBias).toInt().coerceIn(0, nz - 1)
        val header = ((z * ny + y) * nx + x) * 2
        val offset = buffer[header]
        buildList {
            repeat(buffer[header + 1]) { add(buffer[offset + it]) }
            repeat(globalCount) { add(buffer[globalOffset + it]) }
        }
    }
}
