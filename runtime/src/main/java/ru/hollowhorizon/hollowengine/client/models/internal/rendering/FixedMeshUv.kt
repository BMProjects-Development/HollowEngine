package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.InstancedGeometry.Companion.FIXED_UV_LOCATION
import ru.hollowhorizon.hollowengine.client.models.internal.utils.VboWrapper
import ru.hollowhorizon.hollowengine.common.utils.math.Vec2f
import java.nio.FloatBuffer

/** Unmodified entity programs only accept UV0. Reuse an upload for adjacent draws of the same frame. */
internal class FixedMeshUv : AutoCloseable {
    private val buffer = VboWrapper.createArrayBuffer()
    private var data = BufferUtils.createFloatBuffer(0)
    private var active: StaticSlot? = null
    private val window = FloatArray(4)

    fun bind(slot: StaticSlot, stream: MeshInstanceStream, index: Int) {
        val from = index * 4
        if (slot === active && window.indices.all { window[it] == stream.uv[from + it] }) return
        val source = checkNotNull(slot.uv)
        stream.uv.copyInto(window, 0, from, from + 4)
        if (data.capacity() < source.size * 2) data = BufferUtils.createFloatBuffer(source.size * 2)
        remap(source, window, data)
        val offset = slot.firstVertex.toLong() * 2 * Float.SIZE_BYTES
        buffer.allocate(offset + data.remaining().toLong() * Float.SIZE_BYTES, GL33.GL_STREAM_DRAW)
        GL33.glBufferSubData(GL33.GL_ARRAY_BUFFER, offset, data)
        GL33.glVertexAttribPointer(FIXED_UV_LOCATION, 2, GL33.GL_FLOAT, false, 0, 0L)
        GL33.glEnableVertexAttribArray(FIXED_UV_LOCATION)
        active = slot
    }

    fun unbind(): Boolean {
        val changed = active != null
        active = null
        return changed
    }

    override fun close() = buffer.delete()

    companion object {
        fun remap(source: Array<Vec2f>, window: FloatArray, output: FloatBuffer) {
            output.clear()
            for (uv in source) output.put(window[0] + uv.x * window[2]).put(window[1] + uv.y * window[3])
            output.flip()
        }
    }
}
