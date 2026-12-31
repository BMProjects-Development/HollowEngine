package ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr

import ru.hollowhorizon.hollowengine.client.render.lighting.LocalLightInputs
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.shaderSource
import ru.hollowhorizon.hollowengine.client.shadergraph.*

/** Effect geometry supplies its own albedo, UV window, vertex tint and light map. */
internal object EffectSurface {
    fun parameters(graph: ShaderGraph, code: ShaderGraphCode): List<ShaderGraphProperty> {
        val supplied = setOf(ModelProperties.ALBEDO, ModelProperties.ENVIRONMENT_MAP)
        return graph.modelParameters(code, null, surfaceOnly = true).filter { it.name !in supplied || graph.property(it.name) != null }
    }

    fun module(lit: Boolean) = buildString {
        appendLine(shaderSource("lighting/effect_color.glsl"))
        if (!lit) return@buildString
        for (input in LocalLightInputs.inputs) {
            val suffix = if (input.count == 1) "" else "[${input.count}]"
            appendLine("uniform ${input.type} ${input.name}$suffix;")
        }
        appendLine(Principled.surface)
        appendLine(mappedNormal)
        appendLine(Principled.brdf)
        appendLine(shaderSource("lighting/local_lights.glsl"))
        appendLine(shaderSource("lighting/local_brdf.glsl"))
        appendLine(shaderSource("lighting/effect.glsl"))
    }

    fun fragment(code: ShaderGraphCode, properties: List<ShaderGraphProperty>) = buildString {
        val lit = code.shading == ShaderNodeLibrary.PRINCIPLED
        fun param(name: String, default: String) = if (properties.any { it.name == name }) propertyUniform(name) else default
        fun sample(name: String, default: String) = if (properties.any { it.name == name })
            "texture(${propertyUniform(name)}, sg_texture_uv)" else default
        if (properties.any { it.name == ModelProperties.TINT } && code.properties.none { it.name == ModelProperties.TINT }) {
            appendLine("sg_color *= ${propertyUniform(ModelProperties.TINT)};")
        }
        if (ShaderInput.BASE_COLOR in code.inputs || ShaderInput.BASE_ALPHA in code.inputs) {
            appendLine("vec4 sg_baseSample = texture(Sampler0, sg_texture_uv);")
            appendLine(if (lit) "vec3 sg_baseColor = he_EffectLinear(sg_baseSample.rgb) * sg_color.rgb;"
                else "vec3 sg_baseColor = sg_baseSample.rgb * sg_color.rgb;")
            appendLine("float sg_baseAlpha = sg_baseSample.a * sg_color.a;")
        }
        with(ModelProperties) {
            if (ShaderInput.BASE_ROUGHNESS in code.inputs || ShaderInput.BASE_METALLIC in code.inputs) {
                appendLine("vec2 sg_mr = ${sample(METALLIC_ROUGHNESS_MAP, "vec4(1.0)")}.bg;")
                appendLine("float sg_baseMetallic = sg_mr.x * ${param(METALLIC, DEFAULT_METALLIC.toString())};")
                appendLine("float sg_baseRoughness = sg_mr.y * ${param(ROUGHNESS, DEFAULT_ROUGHNESS.toString())};")
            }
            if (ShaderInput.BASE_NORMAL in code.inputs) {
                appendLine("vec3 sg_baseNormal = (${sample(NORMAL_MAP, "vec4(0.5, 0.5, 1.0, 1.0)")}.xyz * 2.0 - 1.0) * vec3(vec2(${param(NORMAL_SCALE, "1.0")}), 1.0);")
            }
            if (ShaderInput.BASE_OCCLUSION in code.inputs) {
                appendLine("float sg_baseOcclusion = mix(1.0, ${sample(OCCLUSION_MAP, "vec4(1.0)")}.r, ${param(OCCLUSION_STRENGTH, "1.0")});")
            }
            if (ShaderInput.BASE_EMISSION in code.inputs) {
                appendLine("vec3 sg_baseEmission = he_EffectLinear(${sample(EMISSION_MAP, "vec4(1.0)")}.rgb) * vertexColor.rgb * ${param(EMISSION, "vec4(0.0)")}.rgb * ${param(EMISSION_STRENGTH, "1.0")};")
            }
        }
        appendLine(code.fragment.text)
        if (lit) {
            val surface = Principled.construct { name, fallback ->
                if (name == SurfaceOutputs.ALPHA_CLIP && code.inheritsCutoff) "sg_baseCutoff"
                else code.outputs[name] ?: fallback
            }
            appendLine("HeSurface he_surface = $surface;")
            appendLine("sg_out_color = he_EffectLight(he_surface, sg_position, sg_normal, sg_view_direction, sg_texture_uv);")
            appendLine("sg_out_alpha = he_surface.alpha;")
            appendLine("sg_out_alpha_clip = he_surface.cutoff;")
            appendLine("sg_out_emission = he_surface.emission;")
        } else {
            appendLine("sg_out_color = he_EffectLinear(${code.outputs.getValue(SurfaceOutputs.COLOR)});")
            appendLine("sg_out_alpha = ${code.outputs.getValue(SurfaceOutputs.ALPHA)};")
            if (!code.inheritsCutoff) appendLine("sg_out_alpha_clip = ${code.outputs.getValue(SurfaceOutputs.ALPHA_CLIP)};")
            code.outputs[SurfaceOutputs.EMISSION]?.let { appendLine("sg_out_emission = $it;") }
        }
    }
}
