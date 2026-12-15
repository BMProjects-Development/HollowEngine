package ru.hollowhorizon.hollowengine.client.ui.panels

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.AbstractTexture
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.ResourceManager
import org.lwjgl.opengl.GL30
import ru.hollowhorizon.hollowengine.client.ui.HollowUiFrame
import ru.hollowhorizon.hollowengine.client.ui.render.*
import ru.hollowhorizon.hollowengine.common.ui.scene.SurfaceResolution
import ru.hollowhorizon.hollowengine.common.ui.scene.valid

/** A color attachment published in normal image coordinates, including when sampled by a material. */
internal class UiPanelTexture : AutoCloseable {
    private val renderer = MinecraftUiRenderer()
    private var target: UiFramebuffer? = null
    private val view = TextureView()
    val location: ResourceLocation = ResourceLocation.fromNamespaceAndPath("hollowengine", "ui_panel/${++nextId}")

    fun draw(frame: HollowUiFrame, size: SurfaceResolution, scale: Int, background: Int?) {
        val width = size.width * scale
        val height = size.height * scale
        withOwnRenderTarget {
            val result = target ?: pool.acquire(width, height).also {
                target = it
                view.show(it.texture)
                Minecraft.getInstance().textureManager.register(location, view)
            }
            val canvas = pool.acquire(width, height)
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
                        canvas.framebuffer, 0, 0, width, height, size.width.toFloat(), size.height.toFloat(),
                        scale.toFloat(), transparent = background == null,
                    )
                )
                result.bind()
                uiWriteAlpha(true)
                GL30.glClearColor(0f, 0f, 0f, 0f)
                GL30.glClear(GL30.GL_COLOR_BUFFER_BIT)
                UiTextureEffects.publishImage(canvas.texture, size.width.toFloat(), size.height.toFloat())
            } finally {
                pool.release(canvas)
            }
        }
    }

    override fun close() {
        renderer.close()
        target?.let {
            Minecraft.getInstance().textureManager.release(location)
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
