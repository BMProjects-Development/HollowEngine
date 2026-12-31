package ru.hollowhorizon.hollowengine.client.render.lighting

import com.mojang.blaze3d.platform.GlStateManager
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL33.*
import org.lwjgl.opengl.GL44.GL_TEXTURE_BUFFER_BINDING
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.models.internal.utils.VboWrapper
import ru.hollowhorizon.hollowengine.client.render.FrameStorage
import ru.hollowhorizon.hollowengine.client.render.cluster.ClusterGrid
import ru.hollowhorizon.hollowengine.client.render.decals.DecalRecords
import ru.hollowhorizon.hollowengine.client.render.decals.ProjectionAtlas
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowSet
import ru.hollowhorizon.hollowengine.client.render.volumetric.VolumeRenderer

enum class ClusterDebug(internal val mode: Int) { OFF(0), DENSITY(1), COVERAGE(2), CELLS(3) }

/** Timings are CPU nanoseconds. Submission includes the two streaming uploads, not GPU execution. */
data class ClusterStatistics(
    val revision: Long = 0,
    val visible: Int = 0, val uploaded: Int = 0,
    val nx: Int = 0, val ny: Int = 0, val nz: Int = 0,
    val references: Long = 0, val global: Int = 0, val peak: Int = 0,
    val bytes: Int = 0,
    val collectNanos: Long = 0, val buildNanos: Long = 0, val uploadNanos: Long = 0,
    val decals: Int = 0, val atlasBytes: Long = 0, val atlasCopies: Int = 0,
)

/** One view owns the two backing textures. Programs own only their assigned texture units. */
internal class ClusteredLightBuffers : AutoCloseable {
    val shadows = ShadowSet()
    val volumes = VolumeRenderer()
    val atlas = ProjectionAtlas()
    private val arrays = ArrayTextureBindings()
    val decals = DecalRecords()
    private val records = LightRecords()
    val shadowCount get() = records.shadowCount
    val pool = ArrayList<SceneLight>()
    var grid = ClusterGrid()
        private set
    private val lights = TextureBuffer(GL_RGBA32F)
    private val cells = TextureBuffer(GL_R32UI)
    private var packed = BufferUtils.createFloatBuffer(0)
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
        volumes.begin()
        frameLights = frame.lights
        statistics = ClusterStatistics(frame.revision, frame.lights.size, collectNanos = frame.collectionNanos, atlasBytes = atlas.bytes)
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
        for (i in frameLights.indices) frameLights[i].clearFrame()
        frameLights = emptyList()
        arrays.restore()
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

    fun prepare(frame: SceneLightFrame?, limit: Int) {
        val current = frame?.revision ?: 0L
        if (revision != current) {
            val visible = frame?.lights?.size ?: 0
            val ordered = records.order(frame?.lights.orEmpty(), limit)
            count = ordered.size
            if (visible > count && !overflow) {
                HollowEngine.LOGGER.warn("Light buffer hardware limit reached. Displaying {} of {} lights", count, visible)
            }
            overflow = visible > count
            atlas.begin()
            decals.clear()
            if (frame != null && (count > 0 || frame.decals.isNotEmpty())) {
                storage.touch()
                upload(frame, limit, ordered)
            } else {
                records.clear()
                if (!lights.ready) initializeEmpty()
            }
            revision = current
        }
    }

    fun bind(frame: SceneLightFrame?, lightUnit: Int, clusterUnit: Int, shadowUnit: Int, atlasUnit: Int, limit: Int) {
        try {
            prepare(frame, limit)
            activate(lightUnit)
            lights.bind()
            activate(clusterUnit)
            cells.bind()
            if (shadowCount > 0) arrays.bind(shadowUnit, shadows.texture)
            arrays.bind(atlasUnit, atlas.activeTexture)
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

    private fun upload(frame: SceneLightFrame, limit: Int, visible: List<SceneLight>) {
        val start = System.nanoTime()
        glGetIntegerv(GL_VIEWPORT, viewport)
        grid.build(frame.projection, viewport[2], viewport[3], frame.viewMatrix, visible, limit)
        pack(visible, frame)
        decals.prepare(frame, viewport[2], viewport[3], limit, packed, grid.buffer)
        atlas.finish()
        val data = decals.dataWithLights(packed)
        val table = decals.cellsWithLights(grid.buffer)
        val built = System.nanoTime()
        val previous = glGetInteger(GL_TEXTURE_BUFFER_BINDING)
        try {
            if (data.hasRemaining()) lights.buffer.uploadData(data, GL_STREAM_DRAW)
            else if (!lights.ready) lights.buffer.allocate(16L, GL_STREAM_DRAW)
            cells.buffer.uploadData(table, GL_STREAM_DRAW)
        } finally {
            glBindBuffer(GL_TEXTURE_BUFFER, previous)
        }
        statistics = ClusterStatistics(
            frame.revision, frame.lights.size, count, grid.nx, grid.ny, grid.nz,
            grid.localReferences, grid.globalCount, grid.peakCount,
            data.remaining() * Float.SIZE_BYTES + table.remaining() * Int.SIZE_BYTES,
            frame.collectionNanos, built - start, System.nanoTime() - built,
            decals.size, atlas.bytes, atlas.copies,
        )
    }

    private fun pack(data: List<SceneLight>, frame: SceneLightFrame) {
        val needed = records.floatCount
        if (packed.capacity() < needed) packed = BufferUtils.createFloatBuffer(maxOf(needed, packed.capacity() * 2))
        packed.clear()
        records.write(frame, data, packed, viewport[2], viewport[3]) { lens, width, height ->
            atlas.image(lens.owner, lens.texture, width, height)
        }
        packed.flip()
    }

    override fun close() {
        storage.forget()
        restore()
        volumes.close()
        atlas.close()
        shadows.close()
        child?.close()
        child = null
        release()
    }

    private fun release() {
        restore()
        decals.clear()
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

}
