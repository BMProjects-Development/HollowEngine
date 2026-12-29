package ru.hollowhorizon.hollowengine.client.render.lighting.shadow.casters

import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL33.*
import org.lwjgl.opengl.GL44.GL_TEXTURE_BUFFER_BINDING

/** Texture and skinning bindings touched by dynamic meshes. Saved once for all lights in a view. */
internal class ShadowDrawState {
    private val shader = RenderSystem.getShader()
    private val active = GlStateManager._getActiveTexture()
    private val textures = IntArray(3) { GlStateManager.TEXTURES[it].binding }
    private val shaderTextures = IntArray(textures.size) { RenderSystem.getShaderTexture(it) }
    private val sampler: Int
    private var skinning: SkinningState? = null

    init {
        RenderSystem.activeTexture(GL_TEXTURE0)
        val caps = GL.getCapabilities()
        sampler = if (caps.OpenGL33 || caps.GL_ARB_sampler_objects) glGetInteger(GL_SAMPLER_BINDING) else 0
        if (sampler != 0) glBindSampler(0, 0)
    }

    fun prepareMeshes() {
        if (skinning == null) skinning = SkinningState()
    }

    fun restore() {
        skinning?.restore()
        RenderSystem.setShader { shader }
        for (unit in textures.indices) {
            RenderSystem.activeTexture(GL_TEXTURE0 + unit)
            RenderSystem.bindTexture(textures[unit])
            RenderSystem.setShaderTexture(unit, shaderTextures[unit])
        }
        if (sampler != 0) glBindSampler(0, sampler)
        RenderSystem.activeTexture(active)
    }

    private class SkinningState {
        private val buffer = glGetInteger(GL_TEXTURE_BUFFER_BINDING)
        private val feedback = glGetInteger(GL_TRANSFORM_FEEDBACK_BUFFER_BINDING)
        private val outputs = IntArray(3) { glGetIntegeri(GL_TRANSFORM_FEEDBACK_BUFFER_BINDING, it) }
        private val starts = LongArray(outputs.size) { if (outputs[it] == 0) 0L else glGetInteger64i(GL_TRANSFORM_FEEDBACK_BUFFER_START, it) }
        private val sizes = LongArray(outputs.size) { if (outputs[it] == 0) 0L else glGetInteger64i(GL_TRANSFORM_FEEDBACK_BUFFER_SIZE, it) }
        private val inputs = IntArray(5) {
            glActiveTexture(GL_TEXTURE0 + it)
            glGetInteger(GL_TEXTURE_BINDING_BUFFER)
        }

        init {
            glActiveTexture(GlStateManager._getActiveTexture())
        }

        fun restore() {
            for (unit in inputs.indices) {
                glActiveTexture(GL_TEXTURE0 + unit)
                glBindTexture(GL_TEXTURE_BUFFER, inputs[unit])
            }
            glActiveTexture(GlStateManager._getActiveTexture())
            glBindBuffer(GL_TEXTURE_BUFFER, buffer)
            for (i in outputs.indices) {
                if (sizes[i] > 0) glBindBufferRange(GL_TRANSFORM_FEEDBACK_BUFFER, i, outputs[i], starts[i], sizes[i])
                else glBindBufferBase(GL_TRANSFORM_FEEDBACK_BUFFER, i, outputs[i])
            }
            glBindBuffer(GL_TRANSFORM_FEEDBACK_BUFFER, feedback)
        }
    }
}
