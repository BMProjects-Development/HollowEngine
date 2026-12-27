package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslPlacement
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.unique
import ru.hollowhorizon.hollowengine.client.shadergraph.MaterialShading
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphCode
import ru.hollowhorizon.hollowengine.client.shadergraph.SurfaceOutputs

private val principled by lazy {
    val path = "/assets/hollowengine/shaders/lighting/principled.glsl"
    checkNotNull(ShaderPatch::class.java.getResourceAsStream(path)).bufferedReader().use { it.readText() }
}

internal fun ShaderPatchScope.vanillaMaterial(id: String, code: ShaderGraphCode, lit: Boolean) {
    program(id, ShaderStage.VERTEX) {
        require(id == GLTF_ENTITY && hasDeclaration("vec4", "Color") && hasDeclaration("vec2", "UV0"))
        declare("out vec4 he_MaterialTint; out vec3 he_ObjectPosition; out vec3 he_MaterialPosition;")
        val main = function("main")
        val viewPosition = main.localInitializers("viewPosition").unique("model view position")
        if (SurfaceOutputs.VERTEX_OFFSET in code.linkedOutputs) {
            uniform("sampler2D", "Sampler0")
            viewPosition.after("viewPosition += he_MaterialOffset(UV0, Color, viewPosition, normalize(NormalMat * Normal), Position, Sampler0);")
        }
        if (lit) {
            declare("out vec3 he_Sky0; out vec3 he_Sky1;")
            main.append("""
                mat3 he_LightFrame = mat3(ModelViewMat) * transpose(NormalMat);
                he_Sky0 = he_LightFrame * Light0_Direction;
                he_Sky1 = he_LightFrame * Light1_Direction;
            """.trimIndent())
        }
        main.append("he_MaterialTint = Color; he_ObjectPosition = Position; he_MaterialPosition = viewPosition;")
    }
    program(id, ShaderStage.FRAGMENT) {
        val main = function("main")
        main.call("linear_fog")
        require(hasDeclaration("vec4", "overlayColor") && hasDeclaration("vec4", "lightMapColor"))
        declare("in vec4 he_MaterialTint; in vec3 he_ObjectPosition; in vec3 he_MaterialPosition;")
        if (lit) {
            require(hasDeclaration("vec3", "he_ViewNormal") && functions("he_LightRadiance").size == 1)
            declare("in vec3 he_Sky0; in vec3 he_Sky1;")
            declare(MaterialShading.brdf, GlslPlacement.BEFORE_MAIN)
            declare(principled, GlslPlacement.BEFORE_MAIN)
        }
        val normal = if (lit) "he_ViewNormal" else "normal.xyz"
        val lighting = if (lit) """
            vec3 he_n = he_MappedNormal(he_MaterialPosition, texCoord0, gl_FrontFacing ? sg_normal : -sg_normal, s.normal);
            vec3 rgb = he_Principled(s, he_n, he_MaterialPosition, he_Linear(lightMapColor.rgb),
                                     he_Sky0, he_Sky1);
        """ else "vec3 rgb = s.baseColor;"
        main.body("""
            vec3 sg_normal = normalize($normal);
            HeSurface s = he_EvaluateMaterial(texCoord0, texture(Sampler0, texCoord0), he_MaterialTint,
                                             he_MaterialPosition, sg_normal, he_ObjectPosition, Sampler0);
            $lighting
            if (s.alpha < s.cutoff) discard;
            rgb = mix(he_Linear(overlayColor.rgb), rgb, overlayColor.a) + s.emission;
            rgb = max(rgb, vec3(0.0));
            rgb = mix(12.92 * rgb, 1.055 * pow(rgb, vec3(1.0 / 2.4)) - 0.055, step(vec3(0.0031308), rgb));
            vec4 color = vec4(rgb, s.alpha) * ColorModulator;
            fragColor = linear_fog(color, vertexDistance, FogStart, FogEnd, FogColor);
        """.trimIndent())
    }
}
