package ru.hollowhorizon.hollowengine.client.render.lighting

import com.mojang.blaze3d.platform.GlStateManager
import org.joml.Vector3f
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL33.*
import org.lwjgl.opengl.GL44.GL_TEXTURE_BUFFER_BINDING
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.models.internal.utils.VboWrapper
import ru.hollowhorizon.hollowengine.client.render.FrameStorage
import ru.hollowhorizon.hollowengine.client.render.cluster.ClusterGrid
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowRecords
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowSet

enum class ClusterDebug(internal val mode: Int) { OFF(0), DENSITY(1), COVERAGE(2), CELLS(3) }

/** Timings are CPU nanoseconds. Submission includes the two streaming uploads, not GPU execution. */
data class ClusterStatistics(
    val revision: Long = 0,
    val visible: Int = 0, val uploaded: Int = 0,
    val nx: Int = 0, val ny: Int = 0, val nz: Int = 0,
    val references: Long = 0, val global: Int = 0, val peak: Int = 0,
    val bytes: Int = 0,
    val collectNanos: Long = 0, val buildNanos: Long = 0, val uploadNanos: Long = 0,
)

/** One view owns the two backing textures. Programs own only their assigned texture units. */
internal class ClusteredLightBuffers : AutoCloseable {
    val shadows = ShadowSet()
    private val records = ShadowRecords()
    val shadowCount get() = records.count
    val pool = ArrayList<SceneLight>()
    var grid = ClusterGrid()
        private set
    private val lights = TextureBuffer(GL_RGBA32F)
    private val cells = TextureBuffer(GL_R32UI)
    private var packed = BufferUtils.createFloatBuffer(0)
    private val vector = Vector3f()
    private val viewport = IntArray(4)
    private val storage = FrameStorage.Entry(::release)
    private var child: ClusteredLightBuffers? = null
    private var saved = IntArray(0)
    private var slots = 0
    private var revision = Long.MIN_VALUE
    private var frameLights: List<SceneLight> = emptyList()
    private var overflow = false
    var count = 0
        private set
    var statistics = ClusterStatistics()
        private set

    fun nested(): ClusteredLightBuffers = child ?: ClusteredLightBuffers().also { child = it }

    fun begin(frame: SceneLightFrame) {
        frameLights = frame.lights
        statistics = ClusterStatistics(frame.revision, frame.lights.size, collectNanos = frame.collectionNanos)
    }

    /** A view can use different free units in each program. Save each binding only on first use. */
    private fun activate(unit: Int) {
        glActiveTexture(GL_TEXTURE0 + unit)
        for (i in 0 until slots step 2) if (saved[i] == unit) return
        if (slots == saved.size) saved = saved.copyOf(maxOf(8, slots * 2))
        saved[slots++] = unit
        saved[slots++] = glGetInteger(GL_TEXTURE_BINDING_BUFFER)
    }

    fun restore() {
        for (i in frameLights.indices) frameLights[i].shadow = null
        frameLights = emptyList()
        shadows.restore()
        if (slots == 0) return
        val active = glGetInteger(GL_ACTIVE_TEXTURE)
        try {
            while (slots != 0) {
                val previous = saved[--slots]
                glActiveTexture(GL_TEXTURE0 + saved[--slots])
                val bound = glGetInteger(GL_TEXTURE_BINDING_BUFFER)
                if (bound == lights.texture || bound == cells.texture) {
                    glBindTexture(GL_TEXTURE_BUFFER, previous)
                }
            }
        } finally {
            glActiveTexture(active)
        }
    }

    fun bind(frame: SceneLightFrame?, lightUnit: Int, clusterUnit: Int, shadowUnit: Int, limit: Int) {
        try {
            val current = frame?.revision ?: 0L
            if (revision != current) {
                val visible = frame?.lights?.size ?: 0
                count = minOf(visible, limit / TEXELS_PER_LIGHT)
                if (visible > count && !overflow) {
                    HollowEngine.LOGGER.warn("Light buffer hardware limit reached. Displaying {} of {} lights", count, visible)
                }
                overflow = visible > count
                if (frame != null && count > 0) {
                    storage.touch()
                    upload(frame, limit)
                } else {
                    records.clear()
                    if (!lights.ready) initializeEmpty()
                }
                revision = current
            }
            activate(lightUnit)
            lights.bind()
            activate(clusterUnit)
            cells.bind()
            shadows.bind(shadowUnit, shadowCount)
        } finally {
            glActiveTexture(GlStateManager._getActiveTexture())
        }
    }

    private fun initializeEmpty() {
        val previous = glGetInteger(GL_TEXTURE_BUFFER_BINDING)
        try {
            lights.buffer.allocate(16L, GL_STREAM_DRAW)
            cells.buffer.allocate(4L, GL_STREAM_DRAW)
        } finally {
            glBindBuffer(GL_TEXTURE_BUFFER, previous)
        }
    }

    private fun upload(frame: SceneLightFrame, limit: Int) {
        val start = System.nanoTime()
        glGetIntegerv(GL_VIEWPORT, viewport)
        val source = if (count < frame.lights.size) frame.lights.subList(0, count) else frame.lights
        val visible = records.order(source, limit - count * TEXELS_PER_LIGHT)
        grid.build(frame.projection, viewport[2], viewport[3], frame.viewMatrix, visible, limit)
        pack(visible, frame)
        val table = grid.buffer
        val built = System.nanoTime()
        val previous = glGetInteger(GL_TEXTURE_BUFFER_BINDING)
        try {
            lights.buffer.uploadData(packed, GL_STREAM_DRAW)
            cells.buffer.uploadData(table, GL_STREAM_DRAW)
        } finally {
            glBindBuffer(GL_TEXTURE_BUFFER, previous)
        }
        statistics = ClusterStatistics(
            frame.revision, frame.lights.size, count, grid.nx, grid.ny, grid.nz,
            grid.localReferences, grid.globalCount, grid.peakCount,
            packed.remaining() * Float.SIZE_BYTES + table.remaining() * Int.SIZE_BYTES,
            frame.collectionNanos, built - start, System.nanoTime() - built,
        )
    }

    private fun pack(data: List<SceneLight>, frame: SceneLightFrame) {
        val view = frame.viewMatrix
        val needed = (data.size * TEXELS_PER_LIGHT + shadowCount * ShadowRecords.STRIDE) * 4
        if (packed.capacity() < needed) packed = BufferUtils.createFloatBuffer(maxOf(needed, packed.capacity() * 2))
        packed.clear()
        for (i in data.indices) {
            val source = data[i]
            val pos = view.transformPosition(source.position, vector)
            packed.put(pos.x).put(pos.y).put(pos.z).put(source.range)
            val axis = if (source.isSpot) view.transformDirection(source.direction, vector).normalize() else vector.zero()
            packed.put(axis.x).put(axis.y).put(axis.z).put(source.innerCos)
            val rgb = vector.set(source.color).mul(source.intensity)
            packed.put(rgb.x).put(rgb.y).put(rgb.z).put(source.outerCos)
        }
        records.write(frame, packed)
        packed.flip()
    }

    override fun close() {
        storage.forget()
        shadows.close()
        child?.close()
        child = null
        release()
    }

    private fun release() {
        restore()
        records.clear()
        revision = Long.MIN_VALUE
        lights.close()
        cells.close()
        packed = BufferUtils.createFloatBuffer(0)
        grid = ClusterGrid()
        pool.clear()
    }

    private class TextureBuffer(private val format: Int) : AutoCloseable {
        private var backing: VboWrapper? = null
        var texture = 0
            private set
        val ready get() = backing != null
        val buffer get() = backing ?: VboWrapper.createTextureBuffer().also { backing = it }

        fun bind() {
            if (texture != 0) glBindTexture(GL_TEXTURE_BUFFER, texture)
            else {
                texture = glGenTextures()
                glBindTexture(GL_TEXTURE_BUFFER, texture)
                glTexBuffer(GL_TEXTURE_BUFFER, format, buffer.id)
            }
        }

        override fun close() {
            if (texture != 0) glDeleteTextures(texture)
            texture = 0
            backing?.delete()
            backing = null
        }
    }

    private companion object {
        const val TEXELS_PER_LIGHT = 3
    }
}
