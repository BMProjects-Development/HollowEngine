package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import ru.hollowhorizon.hollowengine.client.shadergraph.MaterialShading
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGlslVersions
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphCode
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderInput as Input
import ru.hollowhorizon.hollowengine.client.shadergraph.SurfaceOutputs

/** The host supplies coordinates in view space and an unlit texel and tint. The result uses linear RGB. */
internal fun ShaderPatchScope.materialModule(program: String, code: ShaderGraphCode) {
    val slots = modelInputs(code)
    val fragment = stage(program, ShaderStage.FRAGMENT)
    fragment.declare(*slots.toTypedArray())
    fragment.declare(code.materialFragment(fragment))
    if (SurfaceOutputs.VERTEX_OFFSET in code.linkedOutputs) {
        val vertex = stage(program, ShaderStage.VERTEX)
        vertex.declare(*slots.toTypedArray())
        vertex.declare(buildString {
            code.vertexLibraries.forEach { appendLine(it.code) }
            appendLine("vec2 sg_frame_uv(vec2 uv) { return uv; }")
            appendLine("vec3 he_MaterialOffset(vec2 sg_uv, vec4 sg_color, vec3 sg_position, vec3 sg_normal, vec3 sg_object_position, sampler2D Sampler0) {")
            appendLine("vec2 sg_texture_uv = sg_uv; vec3 sg_view_direction = normalize(-sg_position);")
            appendLine(code.vertex.text)
            appendLine("return ${code.outputs.getValue(SurfaceOutputs.VERTEX_OFFSET)}; }")
        })
    }
}

private fun ShaderGraphCode.materialFragment(stage: GlslStage) = buildString {
    val sample = ShaderGlslVersions.textureFunction(stage.version)
    fragmentLibraries.forEach { appendLine(it.code) }
    appendLine(MaterialShading.surface)
    appendLine("""
        vec2 sg_frame_uv(vec2 uv) { return uv; }
        vec3 he_Linear(vec3 rgb) {
            return mix(rgb / 12.92, pow(max((rgb + 0.055) / 1.055, vec3(0.0)), vec3(2.4)), step(vec3(0.04045), rgb));
        }
        HeSurface he_EvaluateMaterial(vec2 sg_uv, vec4 texel, vec4 sg_color, vec3 sg_position,
                                      vec3 sg_normal, vec3 sg_object_position, sampler2D Sampler0) {
            vec2 sg_texture_uv = sg_uv;
            vec3 sg_view_direction = normalize(-sg_position);
            vec3 sg_baseColor = he_Linear(texel.rgb) * sg_color.rgb;
            float sg_baseAlpha = texel.a * sg_color.a;
    """.trimIndent())
    if (Input.BASE_METALLIC in inputs || Input.BASE_ROUGHNESS in inputs) {
        appendLine("vec2 sg_mr = $sample(sg_mrMap, sg_uv).bg * sg_metalRough;")
        appendLine("float sg_baseRoughness = sg_mr.y; float sg_baseMetallic = sg_mr.x;")
    }
    if (Input.BASE_OCCLUSION in inputs) {
        appendLine("float sg_baseOcclusion = mix(1.0, $sample(sg_aoMap, sg_uv).r, sg_aoStrength);")
    }
    if (Input.BASE_EMISSION in inputs) {
        appendLine("vec3 sg_baseEmission = he_Linear($sample(sg_emissionMap, sg_uv).rgb) * sg_emissionFactor;")
    }
    if (Input.BASE_NORMAL in inputs) {
        appendLine("vec3 sg_baseNormal = ($sample(sg_normalMap, sg_uv).xyz * 2.0 - 1.0) * vec3(sg_normalScale, sg_normalScale, 1.0);")
    }
    appendLine(fragment.text)
    val surface = MaterialShading.construct { name, fallback ->
        if (name == SurfaceOutputs.ALPHA_CLIP && inheritsCutoff) Input.BASE_CUTOFF.glsl
        else outputs[name] ?: fallback
    }
    appendLine("return $surface;")
    appendLine("}")
}
