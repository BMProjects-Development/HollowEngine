package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.renderer.ShaderInstance
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.bridge.client.ShaderSamplers
import ru.hollowhorizon.hollowengine.client.models.internal.COLOR_MAP_INDEX
import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderVariants
import ru.hollowhorizon.hollowengine.client.shadergraph.ModelProperties
import ru.hollowhorizon.hollowengine.common.models.MaterialBlend

private const val NORMAL_SAMPLER = "normals"
private const val SPECULAR_SAMPLER = "specular"
internal val MATERIAL_SAMPLERS = listOf(NORMAL_SAMPLER, SPECULAR_SAMPLER)

/** Repeated geometry must pass at equal depth. Save the enclosing state only once per layered view. */
internal inline fun withLayerState(layered: Boolean, draw: () -> Unit) {
    if (!layered) return draw()
    val depth = GL33.glIsEnabled(GL33.GL_DEPTH_TEST)
    val write = GL33.glGetBoolean(GL33.GL_DEPTH_WRITEMASK)
    val comparison = GL33.glGetInteger(GL33.GL_DEPTH_FUNC)
    val cull = GL33.glIsEnabled(GL33.GL_CULL_FACE)
    val blend = GL33.glIsEnabled(GL33.GL_BLEND)
    val srcRgb = GL33.glGetInteger(GL33.GL_BLEND_SRC_RGB)
    val dstRgb = GL33.glGetInteger(GL33.GL_BLEND_DST_RGB)
    val srcAlpha = GL33.glGetInteger(GL33.GL_BLEND_SRC_ALPHA)
    val dstAlpha = GL33.glGetInteger(GL33.GL_BLEND_DST_ALPHA)
    try {
        RenderSystem.depthFunc(GL33.GL_LEQUAL)
        draw()
    } finally {
        RenderSystem.depthMask(write)
        RenderSystem.depthFunc(comparison)
        if (depth) RenderSystem.enableDepthTest() else RenderSystem.disableDepthTest()
        if (cull) RenderSystem.enableCull() else RenderSystem.disableCull()
        GlStateManager._blendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha)
        if (blend) RenderSystem.enableBlend() else RenderSystem.disableBlend()
    }
}

internal fun PbrMaterial.bind(shader: ShaderInstance, colorLocation: Int) {
    if (colorLocation != -1) {
        GL33.glVertexAttrib4f(colorLocation, color.r, color.g, color.b, color.a)
    }

    if (shader is ShaderSamplers) {
        val textures = shader.`hollowengine$samplers`().`hollowengine$layout`().textures
        textures[NORMAL_SAMPLER]?.let { bindExtraMap(it, maps.getValue(ModelProperties.NORMAL_MAP)) }
        textures[SPECULAR_SAMPLER]?.let { bindExtraMap(it, maps.getValue(ModelProperties.SPECULAR_MAP)) }
    }

    RenderSystem.activeTexture(COLOR_MAP_INDEX)
    val writer = ShaderVariants.writer(shader)
    writer?.write(this)
    RenderSystem.bindTexture(texture.textureId())

    if (doubleSided) RenderSystem.disableCull() else RenderSystem.enableCull()
    if (writer?.depthOnly == true) {
        RenderSystem.enableDepthTest()
        RenderSystem.depthMask(true)
        RenderSystem.disableBlend()
        return
    }
    if (depthTest) RenderSystem.enableDepthTest() else RenderSystem.disableDepthTest()
    RenderSystem.depthMask(depthWrite)

    when (blend) {
        MaterialBlend.OPAQUE -> RenderSystem.disableBlend()
        MaterialBlend.BLEND -> {
            RenderSystem.enableBlend()
            RenderSystem.defaultBlendFunc()
        }
        MaterialBlend.MULTIPLY -> {
            RenderSystem.enableBlend()
            RenderSystem.blendFunc(GL33.GL_DST_COLOR, GL33.GL_ZERO)
        }
        MaterialBlend.ADDITIVE -> {
            RenderSystem.enableBlend()
            RenderSystem.blendFunc(GL33.GL_SRC_ALPHA, GL33.GL_ONE)
        }
    }
}

private fun bindExtraMap(unit: Int, map: ModelTexture) {
    RenderSystem.activeTexture(COLOR_MAP_INDEX + unit)
    RenderSystem.bindTexture(map.textureId())
}
