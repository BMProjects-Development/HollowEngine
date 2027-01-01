package ru.hollowhorizon.hollowengine.client.render.volumetric

import it.unimi.dsi.fastutil.longs.LongCollection
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.SectionPos
import net.minecraft.world.level.LightLayer
import org.joml.Matrix3f
import org.joml.Vector3f
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL33.*
import ru.hollowhorizon.hollowengine.bridge.client.TerrainSectionEvents
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.render.FrameStorage
import ru.hollowhorizon.hollowengine.client.render.plainUnpack
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLightFrame
import kotlin.math.*

internal class LightBox(private val low: Vector3f, private val high: Vector3f, private val margin: Float) {
    fun region(frame: SceneLightFrame, part: VolumePart, center: Vector3f): LightRegion {
        val basis = Matrix3f(frame.viewToWorld).mul(Matrix3f(part.matrix))
        part.matrix.getTranslation(center)
        frame.viewToWorld.transform(center)
        center.add(basis.transform(low.add(high, Vector3f()).mul(0.5f)))
        val half = high.sub(low, Vector3f()).mul(0.5f)
        val row = Vector3f()
        fun extent(axis: Int) = basis.getRow(axis, row).absolute().dot(half) + margin
        return LightRegion.cover(frame.eye.x() + center.x, frame.eye.y() + center.y, frame.eye.z() + center.z,
            extent(0), extent(1), extent(2))
    }
}

/** World lattice at block centers. Oversized regions keep the same phase at coarser strides. */
internal data class LightRegion(val x: Int, val y: Int, val z: Int, val w: Int, val h: Int, val d: Int, val step: Int) {
    val bytes get() = w * h * d * 2

    /** Clip a light notification to samples on this lattice, including sparse grids. */
    fun affected(sx: Int, sy: Int, sz: Int): LightRegion? {
        fun first(start: Int, section: Int) = max(0, ((section shl 4) - start + step - 1).floorDiv(step))
        fun end(start: Int, count: Int, section: Int) = min(count, (((section + 1) shl 4) - start + step - 1).floorDiv(step))
        val i = first(x, sx)
        val k = first(z, sz)
        val j = first(y, sy)
        val width = end(x, w, sx) - i
        val depth = end(z, d, sz) - k
        val height = end(y, h, sy) - j
        if (minOf(width, height, depth) <= 0) return null
        return LightRegion(x + i * step, y + j * step, z + k * step, width, height, depth, step)
    }

    fun union(other: LightRegion): LightRegion {
        val a = min(x, other.x)
        val b = min(y, other.y)
        val c = min(z, other.z)
        return LightRegion(a, b, c, (max(x + w * step, other.x + other.w * step) - a) / step,
            (max(y + h * step, other.y + other.h * step) - b) / step,
            (max(z + d * step, other.z + other.d * step) - c) / step, step)
    }

    companion object {
        const val LIMIT = 48
        private const val TILE = 8

        fun cover(x: Double, y: Double, z: Double, rx: Float, ry: Float, rz: Float): LightRegion {
            fun snap(value: Double) = round(value * 4096.0) / 4096.0
            val diameter = snap(2.0 * maxOf(rx, ry, rz))
            var step = 1
            while (diameter > (LIMIT - 2 * TILE - 2) * step.toDouble() && step < (1 shl 24)) step *= 2
            val tile = step * TILE
            fun start(p: Double, r: Float) = floor((snap(p - r) - step) / tile).toInt() * tile
            fun size(p: Double, r: Float, start: Int) =
                (ceil((snap(p + r) + step - start) / tile).toInt() * TILE).coerceIn(TILE, LIMIT)
            val a = start(x, rx)
            val b = start(y, ry)
            val c = start(z, rz)
            return LightRegion(a, b, c, size(x, rx, a), size(y, ry, b), size(z, rz, c), step)
        }
    }
}

internal class LightRegionCache(
    private val maxRegions: Int, private val maxBytes: Int,
    private val allocate: (LightRegion) -> Int, private val release: (Int) -> Unit,
) {
    class Entry(val texture: Int, var frame: Long, var dirty: LightRegion?)

    private val entries = LinkedHashMap<LightRegion, Entry>(16, 0.75f, true)
    var bytes = 0
        private set

    fun acquire(key: LightRegion, frame: Long): Entry? {
        entries[key]?.let {
            it.frame = frame
            return it
        }
        while (entries.size >= maxRegions || bytes + key.bytes > maxBytes) {
            val first = entries.entries.firstOrNull() ?: return null
            if (first.value.frame == frame) return null
            release(first.value.texture)
            bytes -= first.key.bytes
            entries.remove(first.key)
        }
        val entry = Entry(allocate(key), frame, key)
        entries[key] = entry
        bytes += key.bytes
        return entry
    }

    fun invalidate(x: Int, y: Int, z: Int) {
        for ((key, entry) in entries) {
            if (entry.dirty == key) continue
            val area = key.affected(x, y, z) ?: continue
            entry.dirty = entry.dirty?.union(area) ?: area
        }
    }

    fun clear() {
        entries.values.forEach { release(it.texture) }
        entries.clear()
        bytes = 0
    }
}

/** Shared by all views. Only the light levels are cached, so time and torch flicker stay live. */
internal object VolumeWorldLight {
    private val cache = LightRegionCache(128, 8 * 1024 * 1024, ::allocate, ::glDeleteTextures)
    private val pixels = BufferUtils.createByteBuffer(LightRegion.LIMIT * LightRegion.LIMIT * LightRegion.LIMIT * 2)
    private val storage = FrameStorage.Entry(::clear)
    private var world: ClientLevel? = null
    val bytes get() = cache.bytes

    private fun clear() {
        TerrainSectionEvents.onLightChanged = null
        cache.clear()
        world = null
    }

    private fun invalidate(level: ClientLevel, sections: LongCollection) {
        if (level !== world) return
        val iterator = sections.iterator()
        while (iterator.hasNext()) {
            val pos = iterator.nextLong()
            cache.invalidate(SectionPos.x(pos), SectionPos.y(pos), SectionPos.z(pos))
        }
    }

    fun bind(level: ClientLevel, frame: SceneLightFrame, part: VolumePart, box: LightBox, origin: Int) {
        storage.touch()
        if (world !== level) {
            clear()
            world = level
            TerrainSectionEvents.onLightChanged = TerrainSectionEvents.LightListener(::invalidate)
        }
        val center = Vector3f()
        val region = box.region(frame, part, center)
        val eye = frame.eye
        val entry = cache.acquire(region, TickHandler.renderFrame)
        if (entry == null) {
            val pos = BlockPos.containing(eye.x() + center.x, eye.y() + center.y, eye.z() + center.z)
            glUniform4f(origin, level.getBrightness(LightLayer.BLOCK, pos) / 15f,
                level.getBrightness(LightLayer.SKY, pos) / 15f, 0f, 0f)
            return
        }
        glUniform4f(origin, (eye.x() - region.x - 0.5).toFloat(), (eye.y() - region.y - 0.5).toFloat(),
            (eye.z() - region.z - 0.5).toFloat(), 1f / region.step)
        glBindTexture(GL_TEXTURE_3D, entry.texture)
        val dirty = entry.dirty ?: return
        val cursor = BlockPos.MutableBlockPos()
        pixels.clear()
        with(dirty) {
            for (k in 0 until d) for (j in 0 until h) for (i in 0 until w) {
                cursor.set(x + i * step, y + j * step, z + k * step)
                pixels.put((level.getBrightness(LightLayer.BLOCK, cursor) * 17).toByte())
                pixels.put((level.getBrightness(LightLayer.SKY, cursor) * 17).toByte())
            }
            pixels.flip()
            plainUnpack {
                val height = glGetInteger(GL_UNPACK_IMAGE_HEIGHT)
                val skip = glGetInteger(GL_UNPACK_SKIP_IMAGES)
                try {
                    glPixelStorei(GL_UNPACK_IMAGE_HEIGHT, 0)
                    glPixelStorei(GL_UNPACK_SKIP_IMAGES, 0)
                    glTexSubImage3D(GL_TEXTURE_3D, 0, (x - region.x) / step, (y - region.y) / step,
                        (z - region.z) / step, w, h, d, GL_RG, GL_UNSIGNED_BYTE, pixels)
                } finally {
                    glPixelStorei(GL_UNPACK_IMAGE_HEIGHT, height)
                    glPixelStorei(GL_UNPACK_SKIP_IMAGES, skip)
                }
            }
        }
        entry.dirty = null
    }

    private fun allocate(key: LightRegion): Int {
        val texture = glGenTextures()
        glBindTexture(GL_TEXTURE_3D, texture)
        glTexImage3D(GL_TEXTURE_3D, 0, GL_RG8, key.w, key.h, key.d, 0, GL_RG, GL_UNSIGNED_BYTE, 0L)
        volumeFilters(false)
        return texture
    }
}
