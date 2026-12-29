package ru.hollowhorizon.hollowengine.client.models.internal

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.GameRenderer
import net.minecraft.client.renderer.LightTexture
import net.minecraft.client.renderer.RenderType
import net.minecraft.client.renderer.ShaderInstance
import org.lwjgl.opengl.GL13
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderVariants
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxGlow
import ru.hollowhorizon.hollowengine.client.utils.shouldOverrideShaders
import ru.hollowhorizon.hollowengine.common.registry.ModShaders
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper

fun drawWithShader(
    shader: ShaderInstance = SHADER,
    state: RenderType = translucentShaderState(),
    body: () -> Unit,
) {
    val material = ShaderVariants.writer(shader)
    val depthOnly = material?.depthOnly == true
    if (!depthOnly) state.setupRenderState()
    try {
        RenderSystem.setShader { shader }
        shader.setDefaultUniforms(
            VertexFormat.Mode.TRIANGLES,
            RenderSystem.getModelViewMatrix(),
            RenderSystem.getProjectionMatrix(),
            Minecraft.getInstance().window
        )
        shader.apply()
        if (!depthOnly) VfxGlow.selectModelOutput(material?.emits != null)
        if (material == null) body() else material.scoped(body)
    } finally {
        RenderSystem.depthMask(true)
        RenderSystem.enableDepthTest()
        shader.clear()
        if (!depthOnly) state.clearRenderState()
    }
}

fun PbrMaterial.packedLight(worldLight: Int): Int = if (emissive) LightTexture.FULL_BRIGHT else worldLight

fun opaqueShaderState(): RenderType = RenderType.entityCutoutNoCull(PbrMaterial.MISSING_TEXTURE)

fun translucentShaderState(): RenderType = RenderType.entityTranslucent(PbrMaterial.MISSING_TEXTURE)

val SHADER
    get() = if (IrisHelper.isShadowRendering() || shouldOverrideShaders()) GameRenderer.getRendertypeEntityCutoutShader()!!
    else ModShaders.GLTF_ENTITY

const val COLOR_MAP_INDEX = GL13.GL_TEXTURE0
