package ru.hollowhorizon.hollowengine.fabric.internal

import net.irisshaders.batchedentityrendering.impl.WrappableRenderType
import net.irisshaders.iris.Iris
import net.irisshaders.iris.api.v0.IrisApi
import net.irisshaders.iris.pipeline.ShaderRenderingPipeline
import net.irisshaders.iris.pipeline.WorldRenderingPipeline
import net.irisshaders.iris.uniforms.CapturedRenderingState
import net.irisshaders.iris.vertices.IrisVertexFormats
import net.minecraft.client.renderer.RenderType
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.ModelInstancingBackend
import ru.hollowhorizon.hollowengine.client.utils.InstancingEntityInfo
import ru.hollowhorizon.hollowengine.common.utils.ModList
import ru.hollowhorizon.hollowengine.fabric.internal.rendering.IrisInstancingBackend

object IrisHelper {
    private fun overridingPipeline(): ShaderRenderingPipeline? {
        if (!hasIris) return null
        val pipeline = currentPipeline() as? ShaderRenderingPipeline ?: return null
        return pipeline.takeIf { it.shouldOverrideShaders() }
    }

    @JvmStatic
    fun shouldOverrideShaders() = overridingPipeline() != null

    /** Direct framebuffer binds bypass Iris's RenderTarget tracking. Otherwise ShaderInstance.apply can rebind the world. */
    internal fun withOffscreenTarget(draw: () -> Unit) {
        val pipeline = overridingPipeline() ?: return draw()
        pipeline.setIsMainBound(false)
        try {
            draw()
        } finally {
            pipeline.setIsMainBound(true)
        }
    }

    val hasIris = ModList.isLoaded("iris") || ModList.isLoaded("oculus")

    fun areShadersEnabled() = hasIris && IrisApi.getInstance().config.areShadersEnabled()

    fun shaderPackInUse() = hasIris && IrisApi.getInstance().isShaderPackInUse

    fun isShadowRendering() = hasIris && IrisApi.getInstance().isRenderingShadowPass

    fun currentPipeline(): WorldRenderingPipeline? = if (hasIris) Iris.getPipelineManager().pipelineNullable else null

    fun instancingBackend(): ModelInstancingBackend = IrisInstancingBackend

    fun unwrap(type: RenderType): RenderType {
        var current = type
        while (current is WrappableRenderType) current = current.unwrap()
        return current
    }

    /**
     * Location of an extended entity attribute ([name] such as `at_tangent`) in Iris entity programs, or -1 without Iris.
     * Iris binds locations by the attribute order of its entity vertex format, so they shift when that format changes.
     */
    fun entityAttributeLocation(name: String): Int =
        if (hasIris) IrisVertexFormats.ENTITY.elementAttributeNames.indexOf(name) else -1

    fun capturedEntityInfo(): InstancingEntityInfo = InstancingEntityInfo(
        entity = CapturedRenderingState.INSTANCE.currentRenderedEntity,
        blockEntity = CapturedRenderingState.INSTANCE.currentRenderedBlockEntity,
        item = CapturedRenderingState.INSTANCE.currentRenderedItem
    )
}
