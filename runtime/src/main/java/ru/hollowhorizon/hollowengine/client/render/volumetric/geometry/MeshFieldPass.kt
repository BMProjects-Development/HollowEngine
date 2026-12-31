package ru.hollowhorizon.hollowengine.client.render.volumetric.geometry

import org.lwjgl.opengl.GL33.*
import org.lwjgl.system.MemoryStack
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.SkinningState
import ru.hollowhorizon.hollowengine.client.render.volumetric.volumeBlendEquation
import ru.hollowhorizon.hollowengine.client.render.volumetric.volumeBlendParameter

/** All bindings touched by vertex capture, bounds reduction and layered rasterization. */
internal inline fun <T> meshFieldPass(block: () -> T): T = MemoryStack.stackPush().use { stack ->
    val skin = SkinningState()
    val read = glGetInteger(GL_READ_FRAMEBUFFER_BINDING)
    val write = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING)
    val program = glGetInteger(GL_CURRENT_PROGRAM)
    val vao = glGetInteger(GL_VERTEX_ARRAY_BINDING)
    val buffer = glGetInteger(GL_ARRAY_BUFFER_BINDING)
    val unpack = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING)
    val active = glGetInteger(GL_ACTIVE_TEXTURE)
    val textures = IntArray(3)
    val arrays = IntArray(3)
    val samplers = IntArray(3)
    val viewport = stack.mallocInt(4).also { glGetIntegerv(GL_VIEWPORT, it) }
    val mask = stack.malloc(4).also { glGetBooleani_v(GL_COLOR_WRITEMASK, 0, it) }
    val polygon = stack.mallocInt(2).also { glGetIntegerv(GL_POLYGON_MODE, it) }
    val logic = glGetInteger(GL_LOGIC_OP_MODE)
    val depth = glGetInteger(GL_DEPTH_FUNC)
    val depthWrite = glGetBoolean(GL_DEPTH_WRITEMASK)
    val blend = glIsEnabledi(GL_BLEND, 0)
    val rgb = volumeBlendParameter(GL_BLEND_EQUATION_RGB)
    val alpha = volumeBlendParameter(GL_BLEND_EQUATION_ALPHA)
    val caps = intArrayOf(GL_SCISSOR_TEST, GL_DEPTH_TEST, GL_CULL_FACE, GL_STENCIL_TEST, GL_RASTERIZER_DISCARD,
        GL_COLOR_LOGIC_OP, GL_FRAMEBUFFER_SRGB, GL_PROGRAM_POINT_SIZE, GL_POLYGON_OFFSET_FILL, GL_PRIMITIVE_RESTART)
    val enabled = BooleanArray(caps.size) { glIsEnabled(caps[it]) }
    try {
        for (i in textures.indices) {
            glActiveTexture(GL_TEXTURE0 + i)
            textures[i] = glGetInteger(GL_TEXTURE_BINDING_2D)
            arrays[i] = glGetInteger(GL_TEXTURE_BINDING_2D_ARRAY)
            samplers[i] = glGetInteger(GL_SAMPLER_BINDING)
            glBindSampler(i, 0)
        }
        glActiveTexture(GL_TEXTURE0)
        glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0)
        glPolygonMode(GL_FRONT_AND_BACK, GL_FILL)
        glColorMaski(0, true, true, true, true)
        glDepthMask(true)
        glDepthFunc(GL_LESS)
        glDisablei(GL_BLEND, 0)
        for (cap in caps) glDisable(cap)
        block()
    } finally {
        for (i in caps.indices) if (enabled[i]) glEnable(caps[i]) else glDisable(caps[i])
        glDepthFunc(depth)
        glDepthMask(depthWrite)
        glLogicOp(logic)
        volumeBlendEquation(rgb, alpha)
        if (blend) glEnablei(GL_BLEND, 0) else glDisablei(GL_BLEND, 0)
        glColorMaski(0, mask[0].toInt() != 0, mask[1].toInt() != 0, mask[2].toInt() != 0, mask[3].toInt() != 0)
        glPolygonMode(GL_FRONT_AND_BACK, polygon[0])
        glViewport(viewport[0], viewport[1], viewport[2], viewport[3])
        glBindFramebuffer(GL_READ_FRAMEBUFFER, read)
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, write)
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, buffer)
        glBindBuffer(GL_PIXEL_UNPACK_BUFFER, unpack)
        glUseProgram(program)
        for (i in textures.indices) {
            glActiveTexture(GL_TEXTURE0 + i)
            glBindTexture(GL_TEXTURE_2D, textures[i])
            glBindTexture(GL_TEXTURE_2D_ARRAY, arrays[i])
            glBindSampler(i, samplers[i])
        }
        glActiveTexture(active)
        skin.restore()
    }
}
