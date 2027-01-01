package ru.hollowhorizon.hollowengine.client.render.volumetric

import com.mojang.blaze3d.platform.GlStateManager
import org.lwjgl.opengl.ARBDrawBuffersBlend.glBlendEquationSeparateiARB
import org.lwjgl.opengl.ARBDrawBuffersBlend.glBlendFuncSeparateiARB
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL33.*
import org.lwjgl.opengl.GL40.glBlendEquationSeparatei
import org.lwjgl.opengl.GL40.glBlendFuncSeparatei
import org.lwjgl.opengl.GL41.GL_MAX_VIEWPORTS
import org.lwjgl.opengl.GL41.glGetFloati_v
import org.lwjgl.opengl.GL41.glScissorArrayv
import org.lwjgl.opengl.GL41.glViewportArrayv
import org.lwjgl.system.MemoryStack

/** A global blend call would overwrite the other attachments of an Iris framebuffer. */
internal fun volumeBlendParameter(parameter: Int): Int {
    val caps = GL.getCapabilities()
    return if (caps.OpenGL40 || caps.GL_ARB_draw_buffers_blend) glGetIntegeri(parameter, 0) else glGetInteger(parameter)
}

internal fun volumeBlendEquation(rgb: Int, alpha: Int) {
    val caps = GL.getCapabilities()
    when {
        caps.OpenGL40 -> glBlendEquationSeparatei(0, rgb, alpha)
        caps.GL_ARB_draw_buffers_blend -> glBlendEquationSeparateiARB(0, rgb, alpha)
        else -> glBlendEquationSeparate(rgb, alpha)
    }
}

private fun volumeBlendFactors(src: Int, dst: Int, srcAlpha: Int, dstAlpha: Int) {
    val caps = GL.getCapabilities()
    when {
        caps.OpenGL40 -> glBlendFuncSeparatei(0, src, dst, srcAlpha, dstAlpha)
        caps.GL_ARB_draw_buffers_blend -> glBlendFuncSeparateiARB(0, src, dst, srcAlpha, dstAlpha)
        else -> glBlendFuncSeparate(src, dst, srcAlpha, dstAlpha)
    }
}

/** Unindexed viewport and scissor setters affect every viewport when viewport arrays are available. */
private class VolumeViewports(stack: MemoryStack) {
    private val caps = GL.getCapabilities()
    private val indexed = caps.OpenGL41 || caps.GL_ARB_viewport_array
    private val count = if (indexed) glGetInteger(GL_MAX_VIEWPORTS) else 1
    private val viewports = stack.mallocFloat(count * 4)
    private val scissors = stack.mallocInt(count * 4)
    private val tests = BooleanArray(count)

    init {
        if (indexed) {
            for (index in 0 until count) {
                glGetFloati_v(GL_VIEWPORT, index, viewports.position(index * 4))
                glGetIntegeri_v(GL_SCISSOR_BOX, index, scissors.position(index * 4))
                tests[index] = glIsEnabledi(GL_SCISSOR_TEST, index)
            }
        } else {
            glGetFloatv(GL_VIEWPORT, viewports)
            glGetIntegerv(GL_SCISSOR_BOX, scissors)
            tests[0] = glIsEnabled(GL_SCISSOR_TEST)
        }
    }

    fun restore() {
        if (indexed) {
            glViewportArrayv(0, viewports.rewind())
            glScissorArrayv(0, scissors.rewind())
            for (index in 0 until count) {
                if (tests[index]) glEnablei(GL_SCISSOR_TEST, index) else glDisablei(GL_SCISSOR_TEST, index)
            }
        } else {
            glViewport(viewports[0].toInt(), viewports[1].toInt(), viewports[2].toInt(), viewports[3].toInt())
            glScissor(scissors[0], scissors[1], scissors[2], scissors[3])
            if (tests[0]) glEnable(GL_SCISSOR_TEST) else glDisable(GL_SCISSOR_TEST)
        }
    }
}

/** Volume passes use raw GL and restore each binding before returning to the host pipeline. */
internal fun <T> volumePass(block: () -> T): T = MemoryStack.stackPush().use { stack ->
    val program = glGetInteger(GL_CURRENT_PROGRAM)
    val vao = glGetInteger(GL_VERTEX_ARRAY_BINDING)
    val active = glGetInteger(GL_ACTIVE_TEXTURE)
    val read = glGetInteger(GL_READ_FRAMEBUFFER_BINDING)
    val write = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING)
    val viewports = VolumeViewports(stack)
    val colors = stack.malloc(4)
    glGetBooleani_v(GL_COLOR_WRITEMASK, 0, colors)
    val mask = glGetBoolean(GL_DEPTH_WRITEMASK)
    val depth = glGetInteger(GL_DEPTH_FUNC)
    val enabled = intArrayOf(GL_DEPTH_TEST, GL_STENCIL_TEST, GL_CULL_FACE, GL_FRAMEBUFFER_SRGB, GL_RASTERIZER_DISCARD,
        GL_COLOR_LOGIC_OP, GL_POLYGON_OFFSET_FILL, GL_SAMPLE_ALPHA_TO_COVERAGE, GL_SAMPLE_COVERAGE, GL_SAMPLE_MASK)
    val restore = BooleanArray(enabled.size) { glIsEnabled(enabled[it]) }
    val blend = glIsEnabledi(GL_BLEND, 0)
    val srcRgb = volumeBlendParameter(GL_BLEND_SRC_RGB)
    val dstRgb = volumeBlendParameter(GL_BLEND_DST_RGB)
    val srcAlpha = volumeBlendParameter(GL_BLEND_SRC_ALPHA)
    val dstAlpha = volumeBlendParameter(GL_BLEND_DST_ALPHA)
    val rgbEquation = volumeBlendParameter(GL_BLEND_EQUATION_RGB)
    val alphaEquation = volumeBlendParameter(GL_BLEND_EQUATION_ALPHA)
    val polygon = stack.mallocInt(2)
    glGetIntegerv(GL_POLYGON_MODE, polygon)
    val unpack = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING)
    val secondMask = stack.malloc(4)
    glGetBooleani_v(GL_COLOR_WRITEMASK, 1, secondMask)
    val secondBlend = glIsEnabledi(GL_BLEND, 1)
    val textures = stack.mallocInt(6)
    val volumes = stack.mallocInt(textures.capacity())
    val samplers = stack.mallocInt(textures.capacity())
    for (unit in textures.capacity() - 1 downTo 0) {
        glActiveTexture(GL_TEXTURE0 + unit)
        volumes.put(unit, glGetInteger(GL_TEXTURE_BINDING_3D))
        textures.put(unit, glGetInteger(GL_TEXTURE_BINDING_2D))
        samplers.put(unit, glGetInteger(GL_SAMPLER_BINDING))
    }
    val oldArray = glGetInteger(GL_TEXTURE_BINDING_2D_ARRAY)
    try {
        for (cap in enabled) glDisable(cap)
        glDisable(GL_SCISSOR_TEST)
        glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0)
        for (unit in 0 until textures.capacity()) glBindSampler(unit, 0)
        glDepthMask(false)
        glDepthFunc(GL_LESS)
        glColorMaski(0, true, true, true, true)
        glPolygonMode(GL_FRONT_AND_BACK, GL_FILL)
        volumeBlendEquation(GL_FUNC_ADD, GL_FUNC_ADD)
        volumeBlendFactors(GL_ONE, GL_ONE, GL_ONE, GL_ONE)
        glDisablei(GL_BLEND, 0)
        VolumePrograms.fullscreen()
        block()
    } finally {
        glBindBuffer(GL_PIXEL_UNPACK_BUFFER, unpack)
        for (unit in textures.capacity() - 1 downTo 0) {
            glActiveTexture(GL_TEXTURE0 + unit)
            glBindSampler(unit, samplers[unit])
            glBindTexture(GL_TEXTURE_2D, textures[unit])
            glBindTexture(GL_TEXTURE_3D, volumes[unit])
        }
        glBindTexture(GL_TEXTURE_2D_ARRAY, oldArray)
        glColorMaski(1, secondMask[0].toInt() != 0, secondMask[1].toInt() != 0,
            secondMask[2].toInt() != 0, secondMask[3].toInt() != 0)
        if (secondBlend) glEnablei(GL_BLEND, 1) else glDisablei(GL_BLEND, 1)
        glActiveTexture(active)
        glBindVertexArray(vao)
        glUseProgram(program)
        GlStateManager._glBindFramebuffer(GL_READ_FRAMEBUFFER, read)
        GlStateManager._glBindFramebuffer(GL_DRAW_FRAMEBUFFER, write)
        viewports.restore()
        glDepthMask(mask)
        glDepthFunc(depth)
        glColorMaski(0, colors[0].toInt() != 0, colors[1].toInt() != 0, colors[2].toInt() != 0, colors[3].toInt() != 0)
        glPolygonMode(GL_FRONT_AND_BACK, polygon[0])
        volumeBlendEquation(rgbEquation, alphaEquation)
        volumeBlendFactors(srcRgb, dstRgb, srcAlpha, dstAlpha)
        if (blend) glEnablei(GL_BLEND, 0) else glDisablei(GL_BLEND, 0)
        for (i in enabled.indices) if (restore[i]) glEnable(enabled[i]) else glDisable(enabled[i])
    }
}
