package ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr

import org.joml.Matrix4f
import org.lwjgl.opengl.GL33.glUniform1f
import org.lwjgl.opengl.GL33.glUniform1i
import org.lwjgl.opengl.GL33.glUniformMatrix4fv
import org.lwjgl.system.MemoryStack
import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.MaterialBindings
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.scalar
import ru.hollowhorizon.hollowengine.client.shadergraph.ModelProperties
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphCode
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderInput
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderScalar
import ru.hollowhorizon.hollowengine.common.config.ScreenReflectionQuality

/** Skip the copy only for provably matte draws. A procedural value or packed map needs a per-pixel decision. */
internal fun ShaderGraphCode.reflectionRequest(
    quality: () -> ScreenReflectionQuality = { WorldViews.current.reflections.quality },
): ((PbrMaterial) -> Boolean)? {
    val base = scalarOutputs[ModelProperties.ROUGHNESS]
    val coat = scalarOutputs["Coat"]
    val cover = scalarOutputs["CoatRoughness"]
    val occlusion = scalarOutputs["Occlusion"]
    if (occlusion is ShaderScalar.Literal && occlusion.value == 0f) return null
    val maximum = ScreenReflectionQuality.entries.maxOf { it.roughnessLimit }
    fun matte(source: ShaderScalar?) = source is ShaderScalar.Literal && source.value >= maximum
    if (matte(base) && (matte(cover) || coat is ShaderScalar.Literal && coat.value <= 0f)) return null
    return { material ->
        val limit = quality().roughnessLimit
        !material.isTranslucent && limit > 0f && material.value(occlusion, 1f) != 0f &&
            (material.value(base, 0f) < limit ||
                material.value(coat, 1f) > 0f && material.value(cover, 0f) < limit)
    }
}

private fun PbrMaterial.value(source: ShaderScalar?, unknown: Float): Float = when (source) {
    is ShaderScalar.Literal -> source.value
    is ShaderScalar.Property -> scalar(source.property)
    is ShaderScalar.Input -> {
        if (source.input == ShaderInput.BASE_ROUGHNESS && ModelProperties.METALLIC_ROUGHNESS_MAP !in maps) {
            surface.arguments[ModelProperties.ROUGHNESS] ?: ModelProperties.DEFAULT_ROUGHNESS
        } else unknown
    }
    null -> unknown
}

internal fun MaterialBindings.vanillaReflections(request: (PbrMaterial) -> Boolean) = scene(request) {
    fun source(texture: Int) = if (texture != 0) texture else ModelTexture.MISSING.textureId()
    sharedTexture("he_SceneColor") { source(WorldViews.current.reflections.scene.colorTexture) }
    sharedTexture("he_SceneDepth") { source(WorldViews.current.reflections.scene.depthTexture) }
    sharedUniform<Float>("he_MaxReflectionRoughness") { location ->
        glUniform1f(location, WorldViews.current.reflections.quality.roughnessLimit)
    }
    uniform<Int>("he_ReflectionSteps") { location, material ->
        val steps = WorldViews.current.reflections.steps
        glUniform1i(location, if (steps > 0 && request(material)) steps else 0)
    }
    sharedUniform<Matrix4f>("he_InverseProjection") { location ->
        val frame = WorldViews.current.reflections
        if (frame.steps > 0) MemoryStack.stackPush().use { stack ->
            glUniformMatrix4fv(location, false, frame.inverseProjection.get(stack.mallocFloat(16)))
        }
    }
}
