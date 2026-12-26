package ru.hollowhorizon.hollowengine.fabric.internal.rendering

import net.minecraft.client.renderer.GameRenderer
import ru.hollowhorizon.hollowengine.client.models.internal.SHADER
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.InstancedShaderLayoutMode
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.ShaderInstancingBackend
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.INSTANCED_OPAQUE
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.INSTANCED_SHADOW
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.INSTANCED_TRANSLUCENT
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderBackend
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderVariants
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper

object IrisInstancingBackend : ShaderInstancingBackend(InstancedShaderLayoutMode.RUNTIME) {
    override fun canBatch(): Boolean = IrisHelper.currentPipeline() != null

    override fun instancedShader(translucent: Boolean) = ShaderVariants[
        ShaderBackend.IRIS,
        when {
            IrisHelper.isShadowRendering() -> INSTANCED_SHADOW
            translucent -> INSTANCED_TRANSLUCENT
            else -> INSTANCED_OPAQUE
        }
    ]

    override fun fallbackShader(translucent: Boolean) =
        if (translucent && !IrisHelper.isShadowRendering()) GameRenderer.getRendertypeEntityTranslucentShader() ?: SHADER
        else SHADER
}
