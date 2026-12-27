package ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr

import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import org.joml.Vector2f
import org.joml.Vector3f
import org.lwjgl.opengl.GL33.*
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.hasNormalMap
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.*
import ru.hollowhorizon.hollowengine.client.shadergraph.ModelProperties
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGlslVersions
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphCode
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderInput as Input
import ru.hollowhorizon.hollowengine.client.shadergraph.SurfaceOutputs

/** The host supplies coordinates in view space and an unlit texel and tint. The result uses linear RGB. */
internal fun ShaderPatchScope.materialModule(
    program: String, code: ShaderGraphCode, viewDirection: String = "normalize(-sg_position)",
    extra: MaterialBindings.() -> Unit = {},
) {
    val bindings = MaterialBindings()
    bindings.properties(code)
    bindings.extra()
    val fragmentBody = code.materialFragment(stage(program, ShaderStage.FRAGMENT), bindings, viewDirection)
    val slots = bindings.register(this)
    val fragment = stage(program, ShaderStage.FRAGMENT)
    fragment.declare(*slots.toTypedArray())
    fragment.declare(fragmentBody)
    if (SurfaceOutputs.VERTEX_OFFSET in code.linkedOutputs) {
        val vertex = stage(program, ShaderStage.VERTEX)
        vertex.declare(*slots.toTypedArray())
        vertex.declare(buildString {
            code.vertexLibraries.forEach { appendLine(it.code) }
            appendLine("vec2 sg_frame_uv(vec2 uv) { return uv; }")
            appendLine("vec3 he_MaterialOffset(vec2 sg_uv, vec4 sg_color, vec3 sg_position, vec3 sg_normal, vec3 sg_object_position, sampler2D Sampler0) {")
            appendLine("vec2 sg_texture_uv = sg_uv; vec3 sg_view_direction = $viewDirection;")
            appendLine(code.vertex.text)
            appendLine("return ${code.outputs.getValue(SurfaceOutputs.VERTEX_OFFSET)}; }")
        })
    }
}

private fun ShaderGraphCode.materialFragment(
    stage: GlslStage, bindings: MaterialBindings, viewDirection: String,
) = buildString {
    val sample = ShaderGlslVersions.textureFunction(stage.version)
    fragmentLibraries.forEach { appendLine(it.code) }
    appendLine(Principled.surface)
    appendLine("""
        vec2 sg_frame_uv(vec2 uv) { return uv; }
        vec3 he_Linear(vec3 rgb) {
            return mix(rgb / 12.92, pow(max((rgb + 0.055) / 1.055, vec3(0.0)), vec3(2.4)), step(vec3(0.04045), rgb));
        }
        HeSurface he_EvaluateMaterial(vec2 sg_uv, vec4 texel, vec4 sg_color, vec3 sg_position,
                                      vec3 sg_normal, vec3 sg_object_position, sampler2D Sampler0) {
            vec2 sg_texture_uv = sg_uv;
            vec3 sg_view_direction = $viewDirection;
            vec3 sg_baseColor = he_Linear(texel.rgb) * sg_color.rgb;
            float sg_baseAlpha = texel.a * sg_color.a;
    """.trimIndent())
    if (Input.BASE_CUTOFF in inputs || inheritsCutoff) {
        bindings.uniform<Float>(Input.BASE_CUTOFF.glsl) { location, m -> glUniform1f(location, m.alphaCutoff) }
    }
    if (Input.BASE_METALLIC in inputs || Input.BASE_ROUGHNESS in inputs) {
        bindings.uniform<Vector2f>("sg_metalRough") { location, m ->
            glUniform2f(location,
                m.surface.arguments[ModelProperties.METALLIC] ?: ModelProperties.DEFAULT_METALLIC,
                m.surface.arguments[ModelProperties.ROUGHNESS] ?: ModelProperties.DEFAULT_ROUGHNESS)
        }
        bindings.sampler("sg_mrMap", ModelProperties.METALLIC_ROUGHNESS_MAP)
        appendLine("vec2 sg_mr = $sample(sg_mrMap, sg_uv).bg * sg_metalRough;")
        appendLine("float sg_baseRoughness = sg_mr.y; float sg_baseMetallic = sg_mr.x;")
    }
    if (Input.BASE_OCCLUSION in inputs) {
        bindings.uniform<Float>("sg_aoStrength") { location, m ->
            glUniform1f(location, m.surface.arguments[ModelProperties.OCCLUSION_STRENGTH] ?: ModelProperties.DEFAULT_OCCLUSION_STRENGTH)
        }
        bindings.sampler("sg_aoMap", ModelProperties.OCCLUSION_MAP)
        appendLine("float sg_baseOcclusion = mix(1.0, $sample(sg_aoMap, sg_uv).r, sg_aoStrength);")
    }
    if (Input.BASE_EMISSION in inputs) {
        bindings.sampler("sg_emissionMap", ModelProperties.EMISSION_MAP)
        bindings.uniform<Vector3f>("sg_emissionFactor") { location, m ->
            val c = m.surface.colors[ModelProperties.EMISSION]
            val v = m.surface.vectors[ModelProperties.EMISSION]
            val scale = m.surface.arguments[ModelProperties.EMISSION_STRENGTH] ?: ModelProperties.DEFAULT_EMISSION_STRENGTH
            glUniform3f(location,
                (c?.r ?: v?.getOrNull(0) ?: 0f) * scale,
                (c?.g ?: v?.getOrNull(1) ?: 0f) * scale,
                (c?.b ?: v?.getOrNull(2) ?: 0f) * scale,
            )
        }
        appendLine("vec3 sg_baseEmission = he_Linear($sample(sg_emissionMap, sg_uv).rgb) * sg_emissionFactor;")
    }
    if (Input.BASE_NORMAL in inputs) {
        bindings.uniform<Float>("sg_normalScale") { location, m ->
            glUniform1f(location, m.normalScale())
        }
        bindings.sampler("sg_normalMap", ModelProperties.NORMAL_MAP)
        appendLine("vec3 sg_baseNormal = ($sample(sg_normalMap, sg_uv).xyz * 2.0 - 1.0) * vec3(sg_normalScale, sg_normalScale, 1.0);")
    }
    appendLine(fragment.text)
    val surface = Principled.construct { name, fallback ->
        if (name == SurfaceOutputs.ALPHA_CLIP && inheritsCutoff) Input.BASE_CUTOFF.glsl
        else outputs[name] ?: fallback
    }
    appendLine("return $surface;")
    appendLine("}")
}

/** The neutral texel is encoded in eight bits, so its two midpoint channels cannot be exactly 0.5. */
internal fun PbrMaterial.normalScale(): Float {
    if (!maps[ModelProperties.NORMAL_MAP].hasNormalMap()) return 0f
    return surface.arguments[ModelProperties.NORMAL_SCALE] ?: ModelProperties.DEFAULT_NORMAL_SCALE
}
