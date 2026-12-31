package ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr

import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslPlacement
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.unique
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.*
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphCode
import ru.hollowhorizon.hollowengine.client.shadergraph.SurfaceOutputs
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderInput as GraphInput
import ru.hollowhorizon.hollowengine.client.shadergraph.ModelProperties
import ru.hollowhorizon.hollowengine.common.models.MaterialBlend

internal const val LOCAL_SHADOW = "hollowengine:shadow/entity"

/** Minecraft's textured entity layers use the same vertex layout as the model host. */
internal val entityDepth = shaderPatch(LOCAL_SHADOW, ShaderBackend.VANILLA) {
    resource(MaterialBindings().apply { depthOnly = true })
    program(GLTF_ENTITY, ShaderStage.FRAGMENT) {
        require(hasDeclaration("sampler2D", "Sampler0") && hasDeclaration("vec2", "texCoord0") &&
            hasDeclaration("vec4", "vertexColor"))
        function("main").body("if (texture(Sampler0, texCoord0).a * vertexColor.a < 0.1) discard;")
    }
}

/** Minecraft expands light and fog helpers before the host's projection uniform. */
private fun GlslStage.declareViewDirection() {
    if (!hasDeclaration("mat4", "ProjMat")) uniform("mat4", "ProjMat")
    declare("""
        vec3 he_ViewDirection(vec3 pos) {
            vec3 w = vec3(ProjMat[0][3], ProjMat[1][3], ProjMat[2][3]);
            if (dot(w, w) == 0.0 || dot(pos, pos) < 1e-10) return vec3(0.0, 0.0, 1.0);
            return normalize(-pos);
        }
    """.trimIndent(), GlslPlacement.BEFORE_MAIN)
}

internal fun ShaderPatchScope.vanillaMaterial(id: String, code: ShaderGraphCode, lit: Boolean, shadow: Boolean) {
    val fragment = stage(id, ShaderStage.FRAGMENT)
    val needsNormal = GraphInput.NORMAL in code.inputs
    val materialNormal = if (needsNormal) "he_MaterialNormal" else "vec3(0.0, 0.0, 1.0)"
    fragment.declareViewDirection()
    fragment.declare("""
        vec3 he_Srgb(vec3 rgb) {
            rgb = max(rgb, vec3(0.0));
            return mix(12.92 * rgb, 1.055 * pow(rgb, vec3(1.0 / 2.4)) - 0.055, step(vec3(0.0031308), rgb));
        }
    """.trimIndent())
    if (SurfaceOutputs.VERTEX_OFFSET in code.linkedOutputs) stage(id, ShaderStage.VERTEX).declareViewDirection()
    val reflections = if (lit) code.reflectionRequest() else null
    materialModule(id, code, "he_ViewDirection(sg_position)", GlslPlacement.BEFORE_MAIN) {
        depthOnly = shadow
        if (!shadow) emits = code.emissionRequest()
        if (lit) vanillaEnvironment()
        if (reflections != null) vanillaReflections(reflections)
    }
    program(id, ShaderStage.VERTEX) {
        require(id == GLTF_ENTITY && hasDeclaration("vec4", "Color") && hasDeclaration("vec2", "UV0"))
        declare("out vec4 he_MaterialTint; out vec3 he_ObjectPosition; out vec3 he_MaterialPosition;")
        val main = function("main")
        val viewPosition = main.localInitializers("viewPosition").unique("model view position")
        if (needsNormal) {
            varyingTo(fragment, "vec3", "he_MaterialNormal")
            declare("""
                vec3 he_MaterialViewNormal(mat4 objectToView, vec3 n) {
                    mat3 m = mat3(objectToView);
                    float det = determinant(m);
                    if (abs(det) >= 1e-8 && !isinf(det)) n = transpose(inverse(m)) * n;
                    return normalize(n);
                }
            """.trimIndent(), GlslPlacement.BEFORE_MAIN)
            main.prepend("he_MaterialNormal = he_MaterialViewNormal(ModelViewMat, Normal);")
        }
        if (SurfaceOutputs.VERTEX_OFFSET in code.linkedOutputs) {
            uniform("sampler2D", "Sampler0")
            viewPosition.after("viewPosition += he_MaterialOffset(UV0, Color, viewPosition, $materialNormal, Position, Sampler0);")
        }
        if (lit) {
            require(hasDeclaration("ivec2", "UV2"))
            declare("out vec3 he_Sky0; out vec3 he_Sky1; out vec2 he_LightLevels;")
            main.append("""
                he_LightLevels = clamp(vec2(UV2) / 240.0, 0.0, 1.0);
                mat3 he_LightFrame = mat3(ModelViewMat) * transpose(NormalMat);
                he_Sky0 = he_LightFrame * Light0_Direction;
                he_Sky1 = he_LightFrame * Light1_Direction;
            """.trimIndent())
        }
        main.append("he_MaterialTint = Color; he_ObjectPosition = Position; he_MaterialPosition = viewPosition;")
    }
    program(id, ShaderStage.FRAGMENT) {
        val main = function("main")
        main.assignmentValues("fragColor").unique("model fragment output").call("linear_fog")
        declare("in vec4 he_MaterialTint; in vec3 he_ObjectPosition; in vec3 he_MaterialPosition;")
        val evaluate = """
            HeSurface s = he_EvaluateMaterial(texCoord0, texture(Sampler0, texCoord0), he_MaterialTint,
                                             he_MaterialPosition, normalize($materialNormal), he_ObjectPosition, Sampler0);
        """.trimIndent()
        if (shadow) {
            main.body("$evaluate\nif (s.alpha <= 0.0 || s.alpha < s.cutoff) discard;")
            return@program
        }
        if (!hasDeclaration("vec4", "he_Emission")) declare("""
            #extension GL_ARB_explicit_attrib_location : require
            layout(location = 1) out vec4 he_Emission;
        """.trimIndent())
        require(hasDeclaration("vec4", "overlayColor") && hasDeclaration("vec4", "lightMapColor"))
        if (lit) {
            require(hasDeclaration("vec3", "he_ViewNormal") && functions("he_LightRadiance").size == 1)
            declare("in vec3 he_Sky0; in vec3 he_Sky1; in vec2 he_LightLevels;")
            declare(mappedNormal, GlslPlacement.BEFORE_MAIN)
            declare(Principled.surfaceBrdf, GlslPlacement.BEFORE_MAIN)
            declare(shaderSource("lighting/local_brdf.glsl"), GlslPlacement.BEFORE_MAIN)
            declare(Principled.studio, GlslPlacement.BEFORE_MAIN)
            declare(shaderSource("lighting/environment.glsl"), GlslPlacement.BEFORE_MAIN)
            declare("struct HeReflection { vec4 base; vec4 coat; };")
            if (reflections != null) declare(shaderSource("lighting/reflections.glsl"), GlslPlacement.BEFORE_MAIN)
            declare(shaderSource("lighting/principled.glsl"), GlslPlacement.BEFORE_MAIN)
        }
        val screen = if (reflections == null) "HeReflection(vec4(0.0), vec4(0.0))" else "he_TraceReflection(s, he_n, he_MaterialPosition)"
        val lighting = if (lit) """
            vec3 he_n = he_MappedNormal(he_MaterialPosition, texCoord0, gl_FrontFacing ? he_ViewNormal : -he_ViewNormal, s.normal);
            if (s.alpha < s.cutoff) discard;
            HeDecals he_Layers = he_Decals(he_MaterialPosition);
            s.baseColor = he_DecalLitBase(he_Layers, s.baseColor);
            vec2 he_Props = he_DecalSurface(he_Layers, vec2(s.roughness, s.metallic));
            s.roughness = he_Props.x;
            s.metallic = he_Props.y;
            s.emission = mix(s.emission, vec3(0.0), he_Layers.base.a) + he_Layers.emission;
            vec3 rgb = he_Principled(s, he_n, he_MaterialPosition, lightMapColor.rgb,
                                     he_Sky0, he_Sky1, he_LightLevels, $screen);
            rgb *= 1.0 - he_Layers.unlit;
        """ else """
            if (s.alpha < s.cutoff) discard;
            vec3 rgb = s.baseColor;
        """
        val overlay = if (lit) "overlayColor.rgb * lightMapColor.rgb" else "overlayColor.rgb"
        main.body("""
            $evaluate
            $lighting
            vec4 color = vec4(he_Srgb(rgb + s.emission), s.alpha) * ColorModulator;
            color.rgb = mix($overlay, color.rgb, overlayColor.a);
            fragColor = linear_fog(color, vertexDistance, FogStart, FogEnd, FogColor);
            float visibility = linear_fog_fade(vertexDistance, FogStart, FogEnd) * overlayColor.a;
            he_Emission = vec4(max(s.emission, vec3(0.0)) * ColorModulator.rgb * visibility, color.a);
        """.trimIndent())
    }
}

/** Procedural emission is evaluated per fragment. Plain inherited emission can be culled per material. */
internal fun ShaderGraphCode.emissionRequest(): (PbrMaterial) -> Boolean {
    if (SurfaceOutputs.EMISSION !in linkedOutputs) return { false }
    if (directInputs[SurfaceOutputs.EMISSION] != GraphInput.BASE_EMISSION) return { it.blend != MaterialBlend.MULTIPLY }
    return { material ->
        val spec = material.surface
        val strength = spec.arguments[ModelProperties.EMISSION_STRENGTH] ?: ModelProperties.DEFAULT_EMISSION_STRENGTH
        val color = spec.colors[ModelProperties.EMISSION]
        val vector = spec.vectors[ModelProperties.EMISSION]
        material.blend != MaterialBlend.MULTIPLY && strength > 0f && when {
            color != null -> color.r > 0f || color.g > 0f || color.b > 0f
            vector != null -> (0 until minOf(3, vector.size)).any { vector[it] > 0f }
            else -> false
        }
    }
}
