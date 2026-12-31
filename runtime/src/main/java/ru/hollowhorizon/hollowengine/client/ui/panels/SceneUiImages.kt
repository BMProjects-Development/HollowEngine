package ru.hollowhorizon.hollowengine.client.ui.panels

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.textures.SceneTextures
import ru.hollowhorizon.hollowengine.client.ui.render.UiPanelView
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.refAddress
import ru.hollowhorizon.hollowengine.common.ui.scene.SurfaceResolution
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSurface
import ru.hollowhorizon.hollowengine.common.ui.scene.availableTo
import ru.hollowhorizon.hollowengine.common.ui.scene.valid
import java.util.UUID

/** Physical dimensions are the logical size multiplied by [scale]. A result is valid through this render frame. */
data class SceneImageRequest(val size: SurfaceResolution, val scale: Int = 1)

fun interface SceneImageSource {
    fun image(request: SceneImageRequest): ResourceLocation?
}

internal fun Mesh.surfaceTexture(): ResourceLocation? {
    if (refAddress("surface") == null) return null
    return surface?.takeIf { it.availableTo(scene) }?.let(SceneTextures::surface) ?: SceneUiImages.missing
}

/** A cache entry owns a single presentation. Recursion is checked by source, independently of resolution. */
internal class SceneImageCache<T : AutoCloseable>(private val create: (UiSurface, SceneImageRequest) -> T) {
    private data class Key(val source: UiSurface, val request: SceneImageRequest, val viewer: UUID?)
    private class Entry<T>(val resource: T) {
        var lastUsed: Long? = null
        var cachedFrame: Long? = null
        var result: ResourceLocation? = null
    }

    private val cache = mutableMapOf<Key, Entry<T>>()
    private val rendering = mutableSetOf<UiSurface>()

    fun request(
        surface: UiSurface, request: SceneImageRequest, viewer: UUID?, frame: Long,
        cacheResult: Boolean = true, render: (T) -> ResourceLocation?,
    ): ResourceLocation? {
        if (!request.size.valid() || request.scale <= 0 || !rendering.add(surface)) return null
        try {
            val key = Key(surface, request, viewer)
            val entry = cache.getOrPut(key) { Entry(create(surface, request)) }
            entry.lastUsed = frame
            if (!cacheResult) return render(entry.resource)
            if (entry.cachedFrame != frame) {
                entry.result = render(entry.resource)
                entry.cachedFrame = frame
            }
            return entry.result
        } finally {
            rendering.remove(surface)
        }
    }

    fun finishFrame(frame: Long) {
        cache.entries.removeIf { (key, entry) ->
            if (entry.lastUsed == frame && key.source.availableTo(key.source.scene)) return@removeIf false
            entry.resource.close()
            true
        }
    }

    fun clear() {
        cache.values.forEach { it.resource.close() }
        cache.clear()
    }
}

/** Passive consumers share a composition. Interactive world panels own separate instances. */
object SceneUiImages {
    internal val missing: ResourceLocation get() = MissingTextureAtlasSprite.getLocation()
    private val cache = SceneImageCache { surface, request ->
        UiPanelInstance(surface, request.size, request.scale, "image", false) {}
    }

    fun source(surface: UiSurface) = SceneImageSource { request -> image(surface, request) }

    fun image(surface: UiSurface, request: SceneImageRequest, view: UiPanelView? = null): ResourceLocation? {
        if (surface.sceneObject == null || surface.scene.context.side != LogicalSide.CLIENT ||
            !RenderSystem.isOnRenderThread() || !surface.availableTo(surface.scene) ||
            !UiPanelTexture.supported(request.size, request.scale)
        ) return null
        val frame = TickHandler.renderFrame
        return cache.request(surface, request, Minecraft.getInstance().player?.uuid, frame, cacheResult = view == null) {
            it.render(frame, System.nanoTime(), view)
        }
    }

    internal fun image(surface: UiSurface?): ResourceLocation {
        val size = surface?.resolution ?: return missing
        return image(surface, SceneImageRequest(size)) ?: missing
    }

    internal fun finishFrame() {
        cache.finishFrame(TickHandler.renderFrame)
        UiPanelTexture.finishFrame()
    }

    internal fun reload() {
        if (!RenderSystem.isOnRenderThread()) {
            RenderSystem.recordRenderCall { reload() }
            return
        }
        cache.clear()
        UiPanels.resetTextures()
    }
}
