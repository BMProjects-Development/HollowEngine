package ru.hollowhorizon.hollowengine.client.render.lighting.shadow

import com.mojang.blaze3d.platform.GlStateManager
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL33.*
import ru.hollowhorizon.hollowengine.bridge.client.TerrainSectionEvents
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.render.FrameStorage
import ru.hollowhorizon.hollowengine.client.render.RenderManager
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLightFrame
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLights
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.casters.ShadowCasters
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.terrain.ShadowTerrain
import ru.hollowhorizon.hollowengine.common.config.LocalShadowQuality
import java.util.function.LongConsumer
import kotlin.math.abs

data class ShadowStatistics(
    val selected: Int = 0, val ready: Int = 0, val terrainFaces: Int = 0, val dynamicFaces: Int = 0,
    val sections: Int = 0, val bytes: Int = 0, val submitNanos: Long = 0,
)

/** Terrain uploads are shared. Atlas bindings and live casters belong to each world view. */
internal object LocalShadows {
    private val active = mutableSetOf<ShadowSet>()
    var rendering = false
        private set

    fun register(set: ShadowSet) {
        if (active.isEmpty()) TerrainSectionEvents.onChanged = LongConsumer { key ->
            ShadowTerrain.invalidate(key)
            for (view in active) view.invalidate(key)
        }
        active.add(set)
    }

    fun unregister(set: ShadowSet) {
        active.remove(set)
        if (active.isEmpty()) {
            TerrainSectionEvents.onChanged = null
            ShadowTerrain.clearSections()
        }
    }

    fun prepare(partialTick: Float) {
        if (rendering || RenderManager.isShadowPass) return
        val level = Minecraft.getInstance().level ?: return
        val view = WorldViews.current
        val frame = view.sceneLights ?: return
        if (!view.visibility.world || frame.studio || !ShadowTerrain.supported) return
        val shadows = frame.buffers.shadows
        if (frame.shadowQuality == LocalShadowQuality.OFF) {
            shadows.close()
            return
        }
        if (frame.lights.none { it.shadow != null }) {
            shadows.idle()
            return
        }
        rendering = true
        try {
            shadowPass {
                try {
                    shadows.update(level, frame, partialTick)
                    SceneLights.shadowsReady(frame)
                } finally {
                    ShadowCasters.endView()
                }
            }
        } finally {
            rendering = false
        }
    }

    fun release() {
        active.toList().forEach(ShadowSet::close)
        ShadowTerrain.release()
        ShadowCasters.release()
    }
}

internal class ShadowSet : AutoCloseable {
    private val atlas = ShadowAtlas()
    private val cache = ShadowCache(atlas)
    private val scheduler = ShadowScheduler()
    private val work = ArrayList<ShadowRequest>()
    private val storage = FrameStorage.Entry(::dispose)
    private val viewport = IntArray(4)
    private var terrainFaces = 0
    private var dynamicFaces = 0
    private var sections = 0
    private var saved = IntArray(0)
    private var savedCount = 0
    private var registered = false
    var statistics = EMPTY
        private set

    fun idle() {
        if (statistics !== EMPTY) {
            scheduler.clear()
            work.clear()
        }
        statistics = EMPTY
    }

    fun invalidate(key: Long) = cache.invalidate(key)

    fun update(level: ClientLevel, frame: SceneLightFrame, partialTick: Float) {
        val start = System.nanoTime()
        val now = TickHandler.renderFrame
        if (!registered) {
            LocalShadows.register(this)
            registered = true
        }
        storage.touch()
        val quality = frame.shadowQuality
        val pages = quality.atlasMiB / ShadowAtlas.PAGE_MIB
        if (pages != atlas.limit) {
            cache.clear()
            atlas.resize(pages)
        }
        glGetIntegerv(GL_VIEWPORT, viewport)
        val pixels = abs(frame.projection.m11()) * viewport[3] * 0.5f
        cache.updateWindow(level, frame.eye)
        val queue = scheduler.schedule(frame.lights, cache, pixels, now, quality.maxResolution)
        work.clear()
        for (request in queue) {
            val current = cache.find(request.key)
            val age = now - (current?.lastUpdate ?: -1L)
            if (current != null && current.canSample(request, frame.lights[request.lightIndex])) {
                request.map = current
                if (age < request.interval && current.faces.none { it.dirty }) continue
            }
            work.add(request)
        }
        work.sortBy { cache.find(it.key)?.lastUpdate ?: it.pendingSince }
        terrainFaces = 0
        dynamicFaces = 0
        sections = 0
        var pixelsSubmitted = 0
        for (i in work.indices) {
            if (i > 0 && (pixelsSubmitted >= quality.pixelBudget || System.nanoTime() - start >= quality.budgetNanos)) break
            val request = work[i]
            val light = frame.lights[request.lightIndex]
            val previous = cache.find(request.key)
            val current = if (previous != null && previous.matches(request, light)) previous else {
                request.map = null
                cache.replace(request, light) ?: continue
            }
            val before = terrainFaces + dynamicFaces
            val batch = ShadowCasters.collect(level, current.origin, current.range, partialTick, current.coverage)
            for (face in current.faces) {
                val dynamic = batch.prepare(face)
                val base = checkNotNull(face.base)
                val redraw = face.dirty || face.animated || face.containsDynamic
                if (redraw) {
                    face.live?.release()
                    face.live = null
                    base.bind()
                    glClear(GL_DEPTH_BUFFER_BIT)
                    face.animated = ShadowTerrain.draw(level, face, face.sections.elements(), face.sections.size)
                    face.dirty = false
                    face.containsDynamic = false
                    terrainFaces++
                    sections += face.sections.size
                }
                if (!dynamic) {
                    face.live?.release()
                    face.live = null
                    continue
                }
                // A moving source/animated face can draw directly into the tile it just cleared.
                if (face.animated || previous !== current && previous != null) {
                    face.containsDynamic = true
                } else {
                    val live = face.live ?: atlas.allocate(current.resolution, overlay = true)
                    if (live != null) {
                        face.live = live
                        atlas.restore(base, live)
                    } else face.containsDynamic = true
                }
                face.bind()
                batch.draw(face)
                dynamicFaces++
            }
            current.lastUpdate = now
            request.map = current
            pixelsSubmitted += (terrainFaces + dynamicFaces - before) * current.resolution * current.resolution
        }
        statistics = ShadowStatistics(queue.size, queue.count { it.map != null }, terrainFaces, dynamicFaces,
            sections, atlas.bytes, System.nanoTime() - start)
    }

    /** The host may leave a sampler object on a free unit, overriding depth comparison. */
    fun bind(unit: Int, count: Int) {
        if (count == 0 || LocalShadows.rendering) return
        val samplers = GL.getCapabilities().let { it.OpenGL33 || it.GL_ARB_sampler_objects }
        glActiveTexture(GL_TEXTURE0 + unit)
        var known = false
        for (i in 0 until savedCount step 3) if (saved[i] == unit) known = true
        if (!known) {
            if (savedCount + 3 > saved.size) saved = saved.copyOf(maxOf(12, saved.size * 2))
            saved[savedCount++] = unit
            saved[savedCount++] = glGetInteger(GL_TEXTURE_BINDING_2D_ARRAY)
            saved[savedCount++] = if (samplers) glGetInteger(GL_SAMPLER_BINDING) else 0
        }
        if (samplers) glBindSampler(unit, 0)
        glBindTexture(GL_TEXTURE_2D_ARRAY, atlas.texture)
    }

    fun restore() {
        if (savedCount == 0) return
        for (i in 0 until savedCount step 3) {
            val unit = saved[i]
            glActiveTexture(GL_TEXTURE0 + unit)
            if (glGetInteger(GL_TEXTURE_BINDING_2D_ARRAY) == atlas.texture) {
                glBindTexture(GL_TEXTURE_2D_ARRAY, saved[i + 1])
                if (saved[i + 2] != 0 && glGetInteger(GL_SAMPLER_BINDING) == 0) glBindSampler(unit, saved[i + 2])
            }
        }
        savedCount = 0
        glActiveTexture(GlStateManager._getActiveTexture())
    }

    override fun close() {
        storage.forget()
        dispose()
    }

    private fun dispose() {
        if (!registered) return
        registered = false
        LocalShadows.unregister(this)
        restore()
        cache.clear()
        atlas.close()
        scheduler.clear()
        work.clear()
        idle()
    }

    private companion object {
        val EMPTY = ShadowStatistics()
    }
}
