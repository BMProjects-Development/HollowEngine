package ru.hollowhorizon.hollowengine.client.models.internal

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.GameRenderer
import net.minecraft.client.renderer.LightTexture
import net.minecraft.client.renderer.RenderType
import net.minecraft.client.renderer.ShaderInstance
import org.lwjgl.opengl.GL13
import ru.hollowhorizon.hollowengine.bridge.mixins.client.ShaderInstanceAccessor
import ru.hollowhorizon.hollowengine.client.utils.shouldOverrideShaders
import ru.hollowhorizon.hollowengine.common.registry.ModShaders
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper

inline fun drawWithShader(
    shader: ShaderInstance = SHADER,
    state: RenderType = translucentShaderState(),
    body: () -> Unit,
) {
    val accessor = shader as ShaderInstanceAccessor

    state.setupRenderState()
    try {
        RenderSystem.setShader { shader }
        shader.setDefaultUniforms(
            VertexFormat.Mode.TRIANGLES,
            RenderSystem.getModelViewMatrix(),
            RenderSystem.getProjectionMatrix(),
            Minecraft.getInstance().window
        )
        shader.apply()
        accessor.samplerLocations().forEachIndexed { texture, location ->
            RenderSystem.glUniform1i(location, texture)
        }
        body()
    } finally {
        shader.clear()
        state.clearRenderState()
    }
}

fun PbrMaterial.packedLight(worldLight: Int): Int = if (emissive) LightTexture.FULL_BRIGHT else worldLight

fun opaqueShaderState(): RenderType = RenderType.entityCutoutNoCull(PbrMaterial.MISSING_TEXTURE)

fun translucentShaderState(): RenderType = RenderType.entityTranslucent(PbrMaterial.MISSING_TEXTURE)

val SHADER
    get() = if (IrisHelper.isShadowRendering() || shouldOverrideShaders()) GameRenderer.getRendertypeEntityCutoutShader()!!
    else ModShaders.GLTF_ENTITY

const val COLOR_MAP_INDEX = GL13.GL_TEXTURE0
