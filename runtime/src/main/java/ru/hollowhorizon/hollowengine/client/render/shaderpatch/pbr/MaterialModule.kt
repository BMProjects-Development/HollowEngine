package ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr

import org.joml.Vector2f
import org.joml.Vector3f
import org.joml.Vector4f
import com.mojang.blaze3d.systems.RenderSystem
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture
import org.lwjgl.opengl.GL33.*
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.hasNormalMap
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.*
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslPlacement
import ru.hollowhorizon.hollowengine.client.shadergraph.ModelProperties
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGlslVersions
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphCode
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderInput as Input
import ru.hollowhorizon.hollowengine.client.shadergraph.SurfaceOutputs

/** The host supplies coordinates in view space and an unlit texel and tint. The result uses linear RGB. */
internal fun ShaderPatchScope.materialModule(
    program: String, code: ShaderGraphCode, viewDirection: String = "normalize(-sg_position)",
    placement: GlslPlacement = GlslPlacement.BEFORE_FUNCTIONS,
    extra: MaterialBindings.() -> Unit = {},
) {
    val bindings = MaterialBindings()
    bindings.properties(code)
    bindings.extra()
    val uv = MaterialUv(code)
    val frameInputs = uv.register(bindings)
    val fragmentBody = code.materialFragment(stage(program, ShaderStage.FRAGMENT).version, bindings, viewDirection, uv.localInput)
    val slots = bindings.register(this)
    val fragment = stage(program, ShaderStage.FRAGMENT)
    val vertex = stage(program, ShaderStage.VERTEX)
    val offset = SurfaceOutputs.VERTEX_OFFSET in code.linkedOutputs
    if (offset) vertex.declare(*slots.toTypedArray())
    else if (uv.enabled) vertex.declare(*frameInputs.toTypedArray())
    uv.install(vertex, fragment, backend)
    fragment.declare(*slots.filterNot { it in frameInputs }.toTypedArray())
    fragment.declare(fragmentBody, placement)
    if (offset) vertex.declare(code.vertexOffsetModule(uv.enabled, viewDirection), placement)
}

internal fun ShaderGraphCode.vertexOffsetModule(framed: Boolean, viewDirection: String) = buildString {
    vertexLibraries.forEach { appendLine(it.code) }
    appendLine("vec3 he_MaterialOffset(vec2 sg_uv, vec4 sg_color, vec3 sg_position, vec3 sg_normal, vec3 sg_object_position, sampler2D Sampler0) {")
    val textureUv = if (framed) "sg_frame_uv(sg_uv)" else "sg_uv"
    appendLine("vec2 sg_texture_uv = $textureUv; vec3 sg_view_direction = $viewDirection;")
    appendLine(vertex.text)
    appendLine("return ${outputs.getValue(SurfaceOutputs.VERTEX_OFFSET)}; }")
}

internal fun ShaderGraphCode.materialFragment(
    version: Int, bindings: MaterialBindings, viewDirection: String, localUv: String,
) = buildString {
    val sample = ShaderGlslVersions.textureFunction(version)
    if (Input.SCENE_DEPTH in inputs || Input.FRAGMENT_DEPTH in inputs) {
        bindings.sharedUniform<Vector4f>("he_DepthProjection") { location ->
            val p = RenderSystem.getProjectionMatrix()
            glUniform4f(location, p.m22(), p.m32(), p.m23(), p.m33())
        }
        appendLine("""
            float he_LinearDepth(float depth) {
                vec4 p = he_DepthProjection;
                float z = depth * 2.0 - 1.0;
                return (p.y - z * p.w) / (p.x - z * p.z);
            }
            float sg_fragment_depth() { return he_LinearDepth(gl_FragCoord.z); }
        """.trimIndent())
    }
    if (Input.SCENE_DEPTH in inputs) {
        bindings.sharedTexture("he_GraphDepth") {
            WorldViews.current.reflections.scene.depthTexture.takeIf { it != 0 } ?: ModelTexture.MISSING.textureId()
        }
        bindings.sharedUniform<Vector4f>("he_DepthViewport") { location ->
            val camera = WorldViews.current.reflections
            val scene = camera.scene
            glUniform4f(location, camera.originX.toFloat(), camera.originY.toFloat(),
                scene.width.toFloat(), scene.height.toFloat())
        }
        appendLine("""
            float sg_scene_depth() {
                if (he_DepthViewport.z <= 0.0) return 1e6;
                vec2 uv = (gl_FragCoord.xy - he_DepthViewport.xy) / he_DepthViewport.zw;
                return he_LinearDepth($sample(he_GraphDepth, uv).r);
            }
        """.trimIndent())
    }
    fragmentLibraries.forEach { appendLine(it.code) }
    appendLine(Principled.surface)
    appendLine("""
        vec3 he_Linear(vec3 rgb) {
            return mix(rgb / 12.92, pow(max((rgb + 0.055) / 1.055, vec3(0.0)), vec3(2.4)), step(vec3(0.04045), rgb));
        }
        HeSurface he_EvaluateMaterial(vec2 sg_texture_uv, vec4 texel, vec4 sg_color, vec3 sg_position,
                                      vec3 sg_normal, vec3 sg_object_position, sampler2D Sampler0) {
            vec2 sg_uv = $localUv;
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
        appendLine("vec2 sg_mr = $sample(sg_mrMap, sg_texture_uv).bg * sg_metalRough;")
        appendLine("float sg_baseRoughness = sg_mr.y; float sg_baseMetallic = sg_mr.x;")
    }
    if (Input.BASE_OCCLUSION in inputs) {
        bindings.uniform<Float>("sg_aoStrength") { location, m ->
            glUniform1f(location, m.surface.arguments[ModelProperties.OCCLUSION_STRENGTH] ?: ModelProperties.DEFAULT_OCCLUSION_STRENGTH)
        }
        bindings.sampler("sg_aoMap", ModelProperties.OCCLUSION_MAP)
        appendLine("float sg_baseOcclusion = mix(1.0, $sample(sg_aoMap, sg_texture_uv).r, sg_aoStrength);")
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
        appendLine("vec3 sg_baseEmission = he_Linear($sample(sg_emissionMap, sg_texture_uv).rgb) * sg_emissionFactor;")
    }
    if (Input.BASE_NORMAL in inputs) {
        bindings.uniform<Float>("sg_normalScale") { location, m ->
            glUniform1f(location, m.normalScale())
        }
        bindings.sampler("sg_normalMap", ModelProperties.NORMAL_MAP)
        appendLine("vec3 sg_baseNormal = ($sample(sg_normalMap, sg_texture_uv).xyz * 2.0 - 1.0) * vec3(sg_normalScale, sg_normalScale, 1.0);")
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
