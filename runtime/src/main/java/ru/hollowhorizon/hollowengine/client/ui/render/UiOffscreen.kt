package ru.hollowhorizon.hollowengine.client.ui.render

import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import org.joml.Matrix4f
import org.lwjgl.opengl.GL33
import org.lwjgl.system.MemoryStack

/**
 * Preserve the enclosing world or UI pass while drawing to a separate attachment.
 */
internal inline fun withOwnRenderTarget(draw: () -> Unit) {
    val read = GL33.glGetInteger(GL33.GL_READ_FRAMEBUFFER_BINDING)
    val write = GL33.glGetInteger(GL33.GL_DRAW_FRAMEBUFFER_BINDING)
    val viewport = IntArray(4).also { GL33.glGetIntegerv(GL33.GL_VIEWPORT, it) }
    val scissorBox = IntArray(4).also { GL33.glGetIntegerv(GL33.GL_SCISSOR_BOX, it) }
    val scissor = GL33.glIsEnabled(GL33.GL_SCISSOR_TEST)
    val clearColor = FloatArray(4).also { GL33.glGetFloatv(GL33.GL_COLOR_CLEAR_VALUE, it) }
    val alpha = uiBlendWritesAlpha
    val depthMask = GL33.glGetBoolean(GL33.GL_DEPTH_WRITEMASK)
    val depthFunc = GL33.glGetInteger(GL33.GL_DEPTH_FUNC)
    val depth = GL33.glIsEnabled(GL33.GL_DEPTH_TEST)
    val blend = GL33.glIsEnabled(GL33.GL_BLEND)
    val srcRgb = GL33.glGetInteger(GL33.GL_BLEND_SRC_RGB)
    val dstRgb = GL33.glGetInteger(GL33.GL_BLEND_DST_RGB)
    val srcAlpha = GL33.glGetInteger(GL33.GL_BLEND_SRC_ALPHA)
    val dstAlpha = GL33.glGetInteger(GL33.GL_BLEND_DST_ALPHA)
    val shader = RenderSystem.getShader()
    val lights = RenderSystem.shaderLightDirections.copyOf()
    val shaderColor = RenderSystem.getShaderColor().copyOf()
    val texture = RenderSystem.getShaderTexture(0)
    val cull = GL33.glIsEnabled(GL33.GL_CULL_FACE)
    val colorMask = MemoryStack.stackPush().use { stack ->
        val mask = stack.malloc(4)
        GL33.glGetBooleanv(GL33.GL_COLOR_WRITEMASK, mask)
        BooleanArray(4) { mask.get(it).toInt() != 0 }
    }
    val projection = Matrix4f(RenderSystem.getProjectionMatrix())
    val sorting = RenderSystem.getVertexSorting()
    val modelView = RenderSystem.getModelViewStack()
    modelView.pushMatrix()
    try {
        disableScissor()
        RenderSystem.colorMask(true, true, true, true)
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
        draw()
    } finally {
        RenderSystem.setProjectionMatrix(projection, sorting)
        modelView.popMatrix()
        RenderSystem.applyModelViewMatrix()
        GL33.glBindFramebuffer(GL33.GL_READ_FRAMEBUFFER, read)
        GL33.glBindFramebuffer(GL33.GL_DRAW_FRAMEBUFFER, write)
        RenderSystem.viewport(viewport[0], viewport[1], viewport[2], viewport[3])
        GL33.glScissor(scissorBox[0], scissorBox[1], scissorBox[2], scissorBox[3])
        if (scissor) GL33.glEnable(GL33.GL_SCISSOR_TEST)
        GL33.glClearColor(clearColor[0], clearColor[1], clearColor[2], clearColor[3])
        uiWriteAlpha(alpha)
        RenderSystem.setShader { shader }
        lights.copyInto(RenderSystem.shaderLightDirections)
        RenderSystem.setShaderColor(shaderColor[0], shaderColor[1], shaderColor[2], shaderColor[3])
        RenderSystem.setShaderTexture(0, texture)
        GlStateManager._blendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha)
        RenderSystem.colorMask(colorMask[0], colorMask[1], colorMask[2], colorMask[3])
        RenderSystem.depthMask(depthMask)
        RenderSystem.depthFunc(depthFunc)
        if (depth) RenderSystem.enableDepthTest() else RenderSystem.disableDepthTest()
        if (blend) RenderSystem.enableBlend() else RenderSystem.disableBlend()
        if (cull) RenderSystem.enableCull() else RenderSystem.disableCull()
    }
}
