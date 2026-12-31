package ru.hollowhorizon.hollowengine.client.ui.panels

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.AbstractTexture
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.ResourceManager
import org.lwjgl.opengl.GL30
import ru.hollowhorizon.hollowengine.client.ui.HollowUiFrame
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.render.*
import ru.hollowhorizon.hollowengine.common.ui.scene.SurfaceResolution
import ru.hollowhorizon.hollowengine.common.ui.scene.valid

/** Materials sample a published straight-alpha image. UI previews can composite the native framebuffer directly. */
internal class UiPanelTexture(private val publish: Boolean = true) : AutoCloseable {
    private val renderer = MinecraftUiRenderer()
    private var target: UiFramebuffer? = null
    val textureId get() = target?.texture ?: 0
    private val view = TextureView()
    val location: ResourceLocation = ResourceLocation.fromNamespaceAndPath("hollowengine", "ui_panel/${++nextId}")

    fun draw(frame: HollowUiFrame, size: SurfaceResolution, scale: Int, background: Int?, panel: UiPanelView? = null) {
        draw(frame, UiRect(0f, 0f, size.width.toFloat(), size.height.toFloat()), size.width * scale, size.height * scale, background, panel = panel)
    }

    /** The editor can preview a large logical viewport in a smaller physical buffer. */
    fun draw(
        frame: HollowUiFrame, window: UiRect, width: Int, height: Int, background: Int?,
        layerPixelLimit: Int = Int.MAX_VALUE,
        panel: UiPanelView? = null,
    ) {
        withOwnRenderTarget {
            val result = targetOf(width, height)
            val canvas = if (publish) pool.acquire(width, height) else result
            try {
                canvas.bind()
                val color = background ?: 0
                GL30.glClearColor(
                    (color shr 16 and 255) / 255f, (color shr 8 and 255) / 255f, (color and 255) / 255f,
                    if (background == null) 0f else 1f,
                )
                GL30.glClear(GL30.GL_COLOR_BUFFER_BIT)
                renderer.render(
                    frame, UiRenderTarget(
                        canvas.framebuffer, 0, 0, width, height, window.width, window.height,
                        minOf(width / window.width, height / window.height), transparent = background == null,
                        originX = window.x, originY = window.y,
                        layerPixelLimit = layerPixelLimit,
                        panel = panel,
                    )
                )
                if (!publish) return@withOwnRenderTarget
                result.bind()
                uiWriteAlpha(true)
                GL30.glClearColor(0f, 0f, 0f, 0f)
                GL30.glClear(GL30.GL_COLOR_BUFFER_BIT)
                UiTextureEffects.publishImage(canvas.texture, window.width, window.height)
            } finally {
                if (publish) pool.release(canvas)
            }
        }
    }

    fun clear() {
        check(publish)
        withOwnRenderTarget {
            targetOf(1, 1).bind()
            GL30.glClearColor(0f, 0f, 0f, 0f)
            GL30.glClear(GL30.GL_COLOR_BUFFER_BIT)
        }
    }

    private fun targetOf(width: Int, height: Int): UiFramebuffer {
        val previous = target
        return previous?.takeIf { it.width == width && it.height == height } ?: pool.acquire(width, height).also {
            target = it
            if (publish) {
                view.show(it.texture)
                if (previous == null) Minecraft.getInstance().textureManager.register(location, view)
            }
            if (previous != null) pool.release(previous)
        }
    }

    /** Publishes framebuffer color with the same UV and alpha conventions as a surface image. */
    fun publishColor(texture: Int, size: SurfaceResolution, opaque: Boolean) {
        check(publish)
        withOwnRenderTarget {
            targetOf(size.width, size.height).bind()
            uiWriteAlpha(true)
            UiTextureEffects.publishImage(texture, size.width.toFloat(), size.height.toFloat(), opaque)
        }
    }

    override fun close() {
        renderer.close()
        target?.let {
            if (publish) Minecraft.getInstance().textureManager.release(location)
            pool.release(it)
        }
        target = null
    }

    private class TextureView : AbstractTexture() {
        fun show(texture: Int) {
            id = texture
        }

        override fun load(resourceManager: ResourceManager) = Unit
        override fun releaseId() = Unit
    }

    companion object {
        private var nextId = 0L
        private val pool = UiFramebufferPool()
        private val retired = mutableListOf<UiPanelTexture>()

        fun supported(size: SurfaceResolution, scale: Int): Boolean {
            if (!size.valid() || scale <= 0) return false
            val limit = RenderSystem.maxSupportedTextureSize() / scale
            return size.width <= limit && size.height <= limit
        }

        /** Draw commands can still reference the old texture until the world and HUD have finished. */
        fun retire(texture: UiPanelTexture) {
            if (RenderSystem.isOnRenderThread()) retired.add(texture)
            else RenderSystem.recordRenderCall { retired.add(texture) }
        }

        fun finishFrame() {
            retired.forEach { it.close() }
            retired.clear()
            pool.trimUnused()
        }
    }
}
