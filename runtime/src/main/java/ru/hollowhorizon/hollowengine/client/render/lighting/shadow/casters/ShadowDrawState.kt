package ru.hollowhorizon.hollowengine.client.render.lighting.shadow.casters

import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL33.*
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.SkinningState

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
}
