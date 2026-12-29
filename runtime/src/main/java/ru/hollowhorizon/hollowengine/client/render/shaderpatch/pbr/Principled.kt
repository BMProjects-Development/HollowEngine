package ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr

import ru.hollowhorizon.hollowengine.client.render.shaderpatch.shaderSource
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.shadergraph.ModelProperties.channel

internal val mappedNormal get() = shaderSource("lighting/mapped_normal.glsl")

/** One field order for the node, its inherited channels, GLSL structure and constructor. */
internal object Principled {
    private val packed = channel(ModelProperties.METALLIC_ROUGHNESS_MAP, "surface", ShaderType.TEXTURE)
    private val panorama = channel(ModelProperties.ENVIRONMENT_MAP, "environment", ShaderType.TEXTURE)

    private val fields = surfaceFields(
        SurfaceField("Roughness", ShaderType.FLOAT, ModelProperties.DEFAULT_ROUGHNESS, source = ShaderInput.BASE_ROUGHNESS,
            parameters = listOf(
                channel(ModelProperties.ROUGHNESS, "surface", ShaderType.FLOAT,
                    ModelProperties.DEFAULT_ROUGHNESS, min = 0f, max = 1f, step = 0.01f),
                packed,
            )),
        SurfaceField("Metallic", ShaderType.FLOAT, ModelProperties.DEFAULT_METALLIC, source = ShaderInput.BASE_METALLIC,
            parameters = listOf(
                channel(ModelProperties.METALLIC, "surface", ShaderType.FLOAT,
                    ModelProperties.DEFAULT_METALLIC, min = 0f, max = 1f, step = 0.01f),
                packed,
            )),
        SurfaceField("Normal", ShaderType.VEC3, 0f, 0f, 1f, source = ShaderInput.BASE_NORMAL, parameters = listOf(
            channel(ModelProperties.NORMAL_MAP, "surface", ShaderType.TEXTURE),
            channel(ModelProperties.NORMAL_SCALE, "surface", ShaderType.FLOAT, ModelProperties.DEFAULT_NORMAL_SCALE,
                requiredTexture = ModelProperties.NORMAL_MAP),
        )),
        SurfaceField("Occlusion", ShaderType.FLOAT, 1f, source = ShaderInput.BASE_OCCLUSION, parameters = listOf(
            channel(ModelProperties.OCCLUSION_MAP, "occlusion", ShaderType.TEXTURE),
            channel(ModelProperties.OCCLUSION_STRENGTH, "occlusion", ShaderType.FLOAT,
                ModelProperties.DEFAULT_OCCLUSION_STRENGTH, min = 0f, max = 1f, step = 0.01f,
                requiredTexture = ModelProperties.OCCLUSION_MAP),
        )),
        SurfaceField("IOR", ShaderType.FLOAT, 1.5f),
        SurfaceField("Coat", ShaderType.FLOAT, 0f),
        SurfaceField("CoatRoughness", ShaderType.FLOAT, 0.1f),
    )

    val surface = fields.joinToString("\n", "struct HeSurface {\n", "\n};") {
        val member = when (it.name) {
            "IOR" -> "ior"
            "AlphaCutoff" -> "cutoff"
            else -> it.name.replaceFirstChar(Char::lowercaseChar)
        }
        "    ${it.type.glsl} $member;"
    }

    fun construct(value: SurfaceValues) = fields.joinToString(prefix = "HeSurface(", postfix = ")") {
        value(surfaceOutputKey(it.name), shaderLiteral(it.type, it.default))
    }

    val surfaceBrdf get() = shaderSource("lighting/bsdf.glsl")
    val brdf get() = shaderSource("lighting/ggx.glsl") + "\n" + surfaceBrdf

    val studio get() = shaderSource("lighting/studio.glsl")

    private fun preview() = listOf(surface, mappedNormal, brdf, studio, shaderSource("lighting/preview.glsl")).joinToString("\n")

    val node = shaderNode(ShaderNodeLibrary.PRINCIPLED, ShaderNodeCategory.SHADING) {
        shading(SurfaceShading(fields, linear = true, module = ::preview, parameters = listOf(panorama)) { value ->
            "sg_principled(${construct(value)}, sg_normal, sg_position, sg_view_direction, sg_uv)"
        })
    }
}
