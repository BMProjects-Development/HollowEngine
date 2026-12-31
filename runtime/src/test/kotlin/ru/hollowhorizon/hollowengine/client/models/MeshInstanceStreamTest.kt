package ru.hollowhorizon.hollowengine.client.models

import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.FixedMeshUv
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.MeshInstanceStream
import ru.hollowhorizon.hollowengine.common.utils.math.Vec2f
import java.nio.FloatBuffer
import kotlin.test.*

class MeshInstanceStreamTest {
    @Test
    fun queuedViewsKeepTheirOwnWindowAndPlacement() {
        val stream = MeshInstanceStream(2, Matrix4f())
        floatArrayOf(0f, 0f, 1f, 1f, 0.5f, 1f, 0.25f, -0.5f).copyInto(stream.uv)
        assertFalse(stream.hasWindow(0))
        assertTrue(stream.hasWindow(1))
        stream.readers++
        assertNotSame(stream, stream.acquire(1, Matrix4f().translation(1f, 0f, 0f)))
        assertEquals(0f, stream.placement.m30())
        stream.readers--
        assertSame(stream, stream.acquire(1, Matrix4f().translation(1f, 0f, 0f)))
        assertEquals(1f, stream.placement.m30())
        assertEquals(1, stream.count)
    }

    @Test
    fun fixedShaderUsesTheSameFlippedAtlasRegionAsInstancing() {
        val data = FloatBuffer.allocate(16)
        FixedMeshUv.remap(arrayOf(Vec2f(0f, 0f), Vec2f(1f, 1f), Vec2f(0.5f, 0.25f)),
            floatArrayOf(0.5f, 1f, 0.25f, -0.5f), data)
        val result = FloatArray(data.remaining())
        data.get(result)
        assertContentEquals(floatArrayOf(0.5f, 1f, 0.75f, 0.5f, 0.625f, 0.875f), result)
    }
}
