package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.ShaderInstance
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.models.internal.drawWithShader
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.models.internal.opaqueShaderState
import ru.hollowhorizon.hollowengine.client.models.internal.translucentShaderState
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.*
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr.LOCAL_SHADOW
import ru.hollowhorizon.hollowengine.common.registry.ModShaders

interface ModelInstancingBackend {
    fun canBatch(): Boolean = true

    fun draw(groups: List<Pair<StaticBatchKey, List<StaticInstance>>>, translucent: Boolean)
}

object VanillaInstancingBackend : ShaderInstancingBackend(InstancedShaderLayoutMode.FIXED) {
    override fun instancedShader(translucent: Boolean) = ShaderVariants[ShaderBackend.VANILLA, INSTANCED_OPAQUE]
    override fun fallbackShader(translucent: Boolean) = ModShaders.GLTF_ENTITY
}

internal object LocalShadowBackend : ShaderInstancingBackend(InstancedShaderLayoutMode.FIXED, localShadow = true) {
    override fun instancedShader(translucent: Boolean): ShaderVariantProgram? = null
    public override fun fallbackShader(translucent: Boolean) = checkNotNull(ShaderVariants[ShaderBackend.VANILLA, LOCAL_SHADOW]).shader
}

abstract class ShaderInstancingBackend(
    private val layout: InstancedShaderLayoutMode,
    private val localShadow: Boolean = false,
) : ModelInstancingBackend {
    protected abstract fun instancedShader(translucent: Boolean): ShaderVariantProgram?
    protected abstract fun fallbackShader(translucent: Boolean): ShaderInstance

    final override fun draw(groups: List<Pair<StaticBatchKey, List<StaticInstance>>>, translucent: Boolean) {
        val state = if (translucent) translucentShaderState() else opaqueShaderState()
        var start = 0
        while (start < groups.size) {
            val first = groups[start].first
            val graph = first.material.surface.graph
            var end = start + 1
            while (end < groups.size && groups[end].first.material.surface.graph == graph) end++
            val range = groups.subList(start, end)
            val programs = ShaderVariants.model(first.material, localShadow)
            val single = programs?.single
            val candidate = if (single == null) instancedShader(translucent) else programs.instanced
            if (candidate != null && range.all { (key, _) ->
                StaticInstanceData.batchLimit(key.slotCount, candidate.bindings.maxBufferTexels) > 0
            }) {
                drawWithShader(candidate.shader, state) {
                    StaticInstanceData.withTransforms(candidate.bindings.textureUnit(TRANSFORMS_UNIFORM)) {
                        range.forEach { (key, instances) ->
                            key.part.geometry.drawInstanced(key, candidate, instances, layout)
                        }
                    }
                }
            } else {
                val shader = single?.shader ?: fallbackShader(translucent)
                drawWithShader(shader, state) {
                    range.forEach { (key, instances) ->
                        key.part.geometry.drawEach(key, shader, instances, layout)
                    }
                }
            }
            start = end
        }
    }
}

inline fun withModelRenderState(body: () -> Unit) {
    val activeTexture = GlStateManager._getActiveTexture()
    val currentVao = GL33.glGetInteger(GL33.GL_VERTEX_ARRAY_BINDING)
    val currentArrayBuffer = GL33.glGetInteger(GL33.GL_ARRAY_BUFFER_BINDING)
    val shaderTexture0 = RenderSystem.getShaderTexture(0)
    val shaderTexture1 = RenderSystem.getShaderTexture(1)
    val shaderTexture2 = RenderSystem.getShaderTexture(2)

    RenderSystem.activeTexture(GL33.GL_TEXTURE2)
    val texture2 = GlStateManager.TEXTURES[GlStateManager.activeTexture].binding
    RenderSystem.bindTexture(HollowModelManager.lightTexture.id)
    RenderSystem.setShaderTexture(2, HollowModelManager.lightTexture.id)

    RenderSystem.activeTexture(GL33.GL_TEXTURE1)
    val texture1 = GlStateManager.TEXTURES[GlStateManager.activeTexture].binding
    Minecraft.getInstance().gameRenderer.overlayTexture().setupOverlayColor()
    RenderSystem.bindTexture(RenderSystem.getShaderTexture(1))
    RenderSystem.setShaderTexture(1, RenderSystem.getShaderTexture(1))
    Minecraft.getInstance().gameRenderer.overlayTexture().teardownOverlayColor()

    RenderSystem.activeTexture(GL33.GL_TEXTURE0)
    val texture0 = GlStateManager.TEXTURES[GlStateManager.activeTexture].binding

    try {
        body()
    } finally {
        RenderSystem.setShaderTexture(0, shaderTexture0)
        RenderSystem.setShaderTexture(1, shaderTexture1)
        RenderSystem.setShaderTexture(2, shaderTexture2)
        RenderSystem.activeTexture(GL33.GL_TEXTURE2)
        RenderSystem.bindTexture(texture2)
        RenderSystem.activeTexture(GL33.GL_TEXTURE1)
        RenderSystem.bindTexture(texture1)
        RenderSystem.activeTexture(GL33.GL_TEXTURE0)
        RenderSystem.bindTexture(texture0)
        RenderSystem.activeTexture(activeTexture)

        RenderSystem.glBindVertexArray(currentVao)
        RenderSystem.glBindBuffer(GL33.GL_ARRAY_BUFFER, currentArrayBuffer)

        GlStateManager._glUseProgram(0)
    }
}
