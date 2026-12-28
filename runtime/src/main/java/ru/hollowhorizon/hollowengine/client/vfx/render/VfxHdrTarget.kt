package ru.hollowhorizon.hollowengine.client.vfx.render

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import org.lwjgl.opengl.GL33.*
import ru.hollowhorizon.hollowengine.client.render.WorldViews

/** Borrows the current ping-pong color and world depth only while drawing before the host's mip generation. */
internal class VfxHdrTarget : AutoCloseable {
    private var framebuffer = 0
    private val viewport = IntArray(4)
    private val bounds = IntArray(4)

    fun draw(color: Int, target: RenderTarget, mask: Int, render: () -> Unit) {
        if (color <= 0) return
        if (framebuffer == 0) framebuffer = glGenFramebuffers()
        val previous = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING)
        val read = glGetInteger(GL_READ_FRAMEBUFFER_BINDING)
        val depthMask = glGetBoolean(GL_DEPTH_WRITEMASK)
        val depthFunc = glGetInteger(GL_DEPTH_FUNC)
        val cull = glIsEnabled(GL_CULL_FACE)
        val shader = RenderSystem.getShader()
        val active = glGetInteger(GL_ACTIVE_TEXTURE)
        glGetIntegerv(GL_VIEWPORT, viewport)
        val scene = WorldViews.current.sceneTextures
        try {
            attach(color, target.depthTextureId)
            if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) return
            bounds[2] = target.width
            bounds[3] = target.height
            RenderSystem.viewport(0, 0, target.width, target.height)
            if (mask == 0) scene.capture(target, 0)
            else if (!scene.captureBound(bounds, mask)) return
            render()
        } finally {
            scene.invalidate()
            attach(0, 0)
            GlStateManager._glBindFramebuffer(GL_READ_FRAMEBUFFER, read)
            GlStateManager._glBindFramebuffer(GL_DRAW_FRAMEBUFFER, previous)
            RenderSystem.viewport(viewport[0], viewport[1], viewport[2], viewport[3])
            RenderSystem.depthMask(depthMask)
            RenderSystem.depthFunc(depthFunc)
            RenderSystem.disableBlend()
            if (cull) RenderSystem.enableCull() else RenderSystem.disableCull()
            RenderSystem.activeTexture(active)
            RenderSystem.setShader { shader }
        }
    }

    private fun attach(color: Int, depth: Int) {
        GlStateManager._glBindFramebuffer(GL_FRAMEBUFFER, framebuffer)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, color, 0)
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, depth, 0)
    }

    override fun close() {
        if (framebuffer != 0) glDeleteFramebuffers(framebuffer)
        framebuffer = 0
    }
}
