package ru.hollowhorizon.hollowengine.client.render.lighting.shadow

import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.BufferUploader
import org.lwjgl.opengl.GL33.*
import org.lwjgl.system.MemoryStack
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper

/** Save the host once per batch. A light never enters LevelRenderer or changes the sun's shadow state. */
internal fun shadowPass(draw: () -> Unit) = IrisHelper.withOffscreenTarget {
    val read = glGetInteger(GL_READ_FRAMEBUFFER_BINDING)
    val write = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING)
    val program = glGetInteger(GL_CURRENT_PROGRAM)
    val vao = glGetInteger(GL_VERTEX_ARRAY_BINDING)
    val vertices = glGetInteger(GL_ARRAY_BUFFER_BINDING)
    val texture = glGetInteger(GL_ACTIVE_TEXTURE)
    val scissor = glIsEnabled(GL_SCISSOR_TEST)
    val depth = glIsEnabled(GL_DEPTH_TEST)
    val depthMask = glGetBoolean(GL_DEPTH_WRITEMASK)
    val depthFunc = glGetInteger(GL_DEPTH_FUNC)
    val clear = glGetDouble(GL_DEPTH_CLEAR_VALUE)
    val cull = glIsEnabled(GL_CULL_FACE)
    val blend = glIsEnabled(GL_BLEND)
    val srcRgb = glGetInteger(GL_BLEND_SRC_RGB)
    val dstRgb = glGetInteger(GL_BLEND_DST_RGB)
    val srcAlpha = glGetInteger(GL_BLEND_SRC_ALPHA)
    val dstAlpha = glGetInteger(GL_BLEND_DST_ALPHA)
    MemoryStack.stackPush().use { stack ->
        val viewport = stack.mallocInt(4)
        val box = stack.mallocInt(4)
        val mask = stack.malloc(4)
        glGetIntegerv(GL_VIEWPORT, viewport)
        glGetIntegerv(GL_SCISSOR_BOX, box)
        glGetBooleanv(GL_COLOR_WRITEMASK, mask)
        try {
            glClearDepth(1.0)
            draw()
        } finally {
            GlStateManager._glBindFramebuffer(GL_READ_FRAMEBUFFER, read)
            GlStateManager._glBindFramebuffer(GL_DRAW_FRAMEBUFFER, write)
            RenderSystem.viewport(viewport[0], viewport[1], viewport[2], viewport[3])
            GlStateManager._scissorBox(box[0], box[1], box[2], box[3])
            if (scissor) GlStateManager._enableScissorTest() else GlStateManager._disableScissorTest()
            glClearDepth(clear)
            RenderSystem.colorMask(mask[0].toInt() != 0, mask[1].toInt() != 0, mask[2].toInt() != 0, mask[3].toInt() != 0)
            RenderSystem.depthMask(depthMask)
            RenderSystem.depthFunc(depthFunc)
            if (depth) RenderSystem.enableDepthTest() else RenderSystem.disableDepthTest()
            if (cull) RenderSystem.enableCull() else RenderSystem.disableCull()
            GlStateManager._blendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha)
            if (blend) RenderSystem.enableBlend() else RenderSystem.disableBlend()
            BufferUploader.invalidate()
            glBindVertexArray(vao)
            glBindBuffer(GL_ARRAY_BUFFER, vertices)
            glUseProgram(program)
            RenderSystem.activeTexture(texture)
        }
    }
}
