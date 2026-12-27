package ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr

import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderPatchScope
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderStage.*
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.*
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphCode
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderInput
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary
import ru.hollowhorizon.hollowengine.client.shadergraph.SurfaceOutputs

internal data class EntityHost(val sampler: String, val tint: String)
private val BSL = EntityHost("texture", "color")
internal val COMPLEMENTARY = EntityHost("tex", "glColor")

internal class IrisMaterialAdapter(
    val id: String,
    val entity: EntityHost,
    val shadow: EntityHost,
    val shadowColor: String,
    val accepts: (Set<String>) -> Boolean,
    val decode: GlslStage.(GlslStage, GlslFunction, (String, String) -> String, Boolean) -> Unit,
)

internal val bslMaterials = IrisMaterialAdapter(
    "bsl", BSL, EntityHost("tex", "color"), "albedo", { "GetMaterials" in it }
) { vertex, main, evaluate, unlit ->
    modelBasis(vertex)
    patchBslCoordinates(vertex, this)
    patchBsl(main, evaluate, unlit)
}

internal val complementaryMaterials = IrisMaterialAdapter(
    "complementary", COMPLEMENTARY, COMPLEMENTARY, "color1", { "GetCustomMaterials" in it }
) { vertex, main, evaluate, unlit ->
    modelBasis(vertex)
    patchComplementaryCoordinates(vertex, this)
    patchComplementary(main, evaluate, unlit)
}

internal val complementaryIntegrated = IrisMaterialAdapter(
    "complementary_integrated", COMPLEMENTARY, COMPLEMENTARY, "color1",
    { "DoLighting" in it && "GetCustomMaterials" !in it },
) { _, main, evaluate, unlit ->
    integratedMaterial(main, evaluate, unlit)
}

/** All passes in one material use the same validated pack convention. */
internal fun ShaderPatchScope.irisMaterial(
    program: String, code: ShaderGraphCode, shadow: Boolean, adapter: IrisMaterialAdapter,
) {
    require(listOf(GEOMETRY, TESS_CONTROL, TESS_EVALUATION).none { hasStage(program, it) }) {
        "Material varyings require a direct vertex-to-fragment interface"
    }
    val vertex = stage(program, VERTEX)
    val fragment = stage(program, FRAGMENT)
    val main = fragment.function("main", emptyList())
    val host = if (shadow) adapter.shadow else adapter.entity
    require(fragment.hasDeclaration("sampler2D", host.sampler) && fragment.hasDeclaration("vec2", "texCoord"))
    require(fragment.hasDeclaration("vec4", host.tint) && vertex.hasDeclaration("vec4", host.tint))
    require(vertex.hasDeclaration("vec2", "texCoord"))
    val evaluate = vertex.materialInputs(fragment, code, host, shadow)
    if (shadow) {
        main.patchShadow(host, adapter.shadowColor, evaluate)
        return
    }

    val unsupported = code.explicitFields.intersect(setOf("Coat", "CoatRoughness", "IOR"))
    require(unsupported.isEmpty()) { "Unsupported material fields: ${unsupported.joinToString()}" }
    adapter.decode(fragment, vertex, main, evaluate, code.shading == ShaderNodeLibrary.UNLIT)
}

private fun GlslStage.modelBasis(vertex: GlslStage) {
    for (name in listOf("normal", "tangent", "binormal")) {
        require(hasDeclaration("vec3", name)) { "Missing entity basis vector $name" }
    }
    require(vertex.hasDeclaration("vec4", "at_tangent"))
    val bitangent = vertex.function("main").calls("cross").filter {
        it.arguments.size == 2 && it.arguments[0].references("at_tangent").size == 1 &&
            it.arguments[1].references("gl_Normal").size == 1
    }.unique("entity bitangent orientation")
    val (tangent, normal) = bitangent.arguments
    bitangent.replace("cross(${normal.source}, ${tangent.source})")
}

/** Offsets and graph inputs use camera view space even when the host projects into a shadow map. */
private fun GlslStage.materialInputs(
    fragment: GlslStage,
    code: ShaderGraphCode,
    host: EntityHost,
    shadow: Boolean,
): (String, String) -> String {
    val main = function("main", emptyList())
    val offset = SurfaceOutputs.VERTEX_OFFSET in code.linkedOutputs
    val needsView = ShaderInput.POSITION in code.inputs || ShaderInput.VIEW_DIRECTION in code.inputs
    val needsNormal = ShaderInput.NORMAL in code.inputs
    val body = StringBuilder()
    fun varying(name: String, value: String): String {
        declare(if (version < 130) "varying vec3 $name;" else "out vec3 $name;")
        fragment.declare(if (fragment.version < 130) "varying vec3 $name;" else "in vec3 $name;")
        body.appendLine("$name = $value;")
        return name
    }

    val toCamera = if (shadow && (offset || needsView || needsNormal)) {
        require(hasDeclaration("mat4", "gbufferModelView") && hasDeclaration("mat4", "shadowModelViewInverse"))
        "gbufferModelView * shadowModelViewInverse * "
    } else ""
    if (offset || needsView) {
        body.appendLine("vec3 he_View = (${toCamera}gl_ModelViewMatrix * gl_Vertex).xyz;")
    }
    if (offset || needsNormal) {
        val matrix = if (shadow) "mat3(gbufferModelView * shadowModelViewInverse) * " else ""
        body.appendLine("vec3 he_Normal = normalize(${matrix}gl_NormalMatrix * gl_Normal);")
    }
    if (offset) {
        val sourceUv = main.assignmentValues("texCoord").unique("entity texture coordinates")
        require(sourceUv.references("gl_MultiTexCoord0").size == 1)
        require(sourceUv.references("gl_TextureMatrix").size == if (shadow) 0 else 1)
        if (!hasDeclaration("sampler2D", host.sampler)) uniform("sampler2D", host.sampler)
        val uv = if (shadow) "gl_MultiTexCoord0.xy" else "(gl_TextureMatrix[0] * gl_MultiTexCoord0).xy"
        body.appendLine("vec3 he_Shift = he_MaterialOffset($uv, gl_Color, he_View, he_Normal, gl_Vertex.xyz, ${host.sampler});")
        body.appendLine("he_View += he_Shift;")
        val shift = if (shadow) {
            require(hasDeclaration("mat4", "shadowModelView") && hasDeclaration("mat4", "gbufferModelViewInverse"))
            "mat3(shadowModelView * gbufferModelViewInverse) * he_Shift"
        } else "he_Shift"
        body.appendLine("vec4 he_VertexVS = gl_ModelViewMatrix * gl_Vertex + vec4($shift, 0.0);")
        main.call("ftransform", 0).replace("gl_ProjectionMatrix * he_VertexVS")
        main.products("gl_ModelViewMatrix", "gl_Vertex").forEach { it.replace("he_VertexVS") }
    }
    val position = if (needsView) varying("he_MaterialView", "he_View") else "vec3(0.0, 0.0, -1.0)"
    val normal = if (needsNormal) "normalize(${varying("he_MaterialNormal", "he_Normal")})" else "vec3(0.0, 0.0, 1.0)"
    val obj = if (ShaderInput.OBJECT_POSITION in code.inputs) varying("he_MaterialObject", "gl_Vertex.xyz") else "vec3(0.0)"
    if (body.isNotEmpty()) main.prepend(body.toString())
    return { uv, texel ->
        "he_EvaluateMaterial($uv, $texel, ${host.tint}, $position, $normal, $obj, ${host.sampler})"
    }
}

private fun GlslFunction.patchShadow(host: EntityHost, name: String, evaluate: (String, String) -> String) {
    val sample = localInitializers(name).unique("entity shadow color")
    sample.requireSample(host, "texCoord")
    sample.after("""
        HeSurface he_Shadow = ${evaluate("texCoord", name)};
        if (he_Shadow.alpha < he_Shadow.cutoff) discard;
        $name.a = he_Shadow.alpha;
    """.trimIndent())
}

internal fun GlslExpression.requireSample(host: EntityHost, uv: String): GlslCall =
    calls().filter {
        it.name in setOf("texture2D", "texture2DLod", "texture2DGradARB", "texture", "textureLod", "textureGrad") &&
            it.arguments.size >= 2 && it.arguments[0].referenceName == host.sampler &&
            it.arguments[1].references(uv).size == 1
    }.unique("albedo sample at $uv")

/** Preserve the pack's UV derivatives, entity overlay, lighting, reflection outputs and output encoding. */
private fun GlslStage.patchBsl(main: GlslFunction, evaluate: (String, String) -> String, unlit: Boolean) {
    val decoder = main.call("GetMaterials", 11)
    require(decoder.arguments.map { it.referenceName } == listOf(
        "smoothness", "metalness", "f0", "emission", "subsurface", "porosity", "ao", "normalMap",
        "newCoord", "dcdx", "dcdy",
    ))
    require(function("GetMaterials").parameterTypes == listOf(
        "float", "float", "float", "float", "float", "float", "float", "vec3", "vec2", "vec2", "vec2",
    ))
    val light = main.call("GetLighting")
    require(light.arguments.first().references("albedo").size == 1)
    val base = main.localInitializers("albedo").unique("entity albedo")
    require(base.references("color").size == 1)
    base.before("vec4 he_Texel;")
    fun capture(sample: GlslCall) = sample.replace("(he_Texel = ${sample.source})")
    capture(base.requireSample(BSL, "texCoord"))
    val remapped = main.assignmentValues("albedo")
    val uv = if (main.calls("GetParallaxCoord").isNotEmpty()) {
        main.call("GetParallaxCoord")
        capture(remapped.unique("parallax sample").requireSample(BSL, "newCoord"))
        "newCoord"
    } else {
        require(remapped.isEmpty()) { "Unexpected albedo replacement" }
        "texCoord"
    }
    main.localInitializers("fresnel3").unique("advanced entity material state").after("""
        HeSurface he_Surface = ${evaluate(uv, "he_Texel")};
        if (he_Surface.alpha < he_Surface.cutoff) discard;
        albedo = vec4(pow(max(he_Surface.baseColor, vec3(0.0)), vec3(1.0 / 2.2)), he_Surface.alpha);
    """.trimIndent())
    require(main.assignmentValues("normalMap").all { it.references("normalMap").isNotEmpty() }) {
        "The pack disables normal maps"
    }
    require(main.assignmentValues("newNormal").any {
        it.references("normalMap").isNotEmpty() && it.references("tbnMatrix").isNotEmpty()
    }) { "Missing tangent-to-view normal transform" }
    decoder.after("""
        smoothness = ${if (unlit) "0.0" else "1.0 - clamp(he_Surface.roughness, 0.0, 1.0)"};
        metalness = clamp(he_Surface.metallic, 0.0, 1.0);
        f0 = 0.04;
        emission = 0.0;
        subsurface = 0.0;
        ao = clamp(he_Surface.occlusion, 0.0, 1.0);
        normalMap = he_Surface.normal;
    """.trimIndent())
    val linear = main.assignmentValues("albedo", "rgb")
    val decoded = linear.filter { it.calls("pow").isNotEmpty() && it.references("albedo").isNotEmpty() }
        .unique("albedo linearization")
    if (unlit) decoded.after("vec3 he_Unlit = albedo.rgb;")
    val diffuse = linear.filter { it.references("fresnel3").isNotEmpty() && it.references("metalness").isNotEmpty() }
        .unique("Fresnel attenuation")
    val highlights = main.calls("GetSpecularHighlight")
    val finalLight = if (highlights.isEmpty()) diffuse else highlights.unique("entity highlight")
    val radiance = modelRadiance(light, "newNormal", unlit)
    finalLight.after(if (unlit) "albedo.rgb = he_Unlit + $radiance;" else "albedo.rgb += $radiance;")
}

/** Keep the host's mask encoder. Both supported entity decoders derive reflection and GGX inputs from it. */
private fun GlslStage.patchComplementary(main: GlslFunction, evaluate: (String, String) -> String, unlit: Boolean) {
    val decoder = function("GetCustomMaterials")
    val call = main.call("GetCustomMaterials", 12)
    require(call.arguments.map { it.referenceName } == listOf(
        "color", "normalM", "lmCoordM", "NdotU", "shadowMult", "smoothnessG", "smoothnessD",
        "highlightMult", "emission", "materialMask", "viewPos", "lViewPos",
    ))
    require(decoder.parameterNames == call.arguments.map { it.referenceName })
    require(hasDeclaration("mat3", "tbnMatrix"))
    val light = main.call("DoLighting")
    require(light.arguments.first().referenceName == "color" && light.arguments.last().referenceName == "emission")
    val color = main.localInitializers("color").unique("entity albedo")
    color.requireSample(COMPLEMENTARY, "texCoord")
    declare("HeSurface he_Surface; vec4 he_Texel;")
    color.after("he_Texel = color;")
    if (decoder.calls("GetParallaxCoord").isNotEmpty()) {
        decoder.call("GetParallaxCoord")
        val remapped = decoder.assignmentValues("color").unique("parallax sample")
        remapped.requireSample(COMPLEMENTARY, "texCoordM")
        remapped.after("he_Texel = color;")
    }
    main.deferEntityCoverage(call)

    val mapped = decoder.assignmentValues("normalM").filter {
        it.references("normalM").size == 1 && it.references("tbnMatrix").size == 1 && it.calls("normalize").size == 1
    }.unique("entity tangent-to-view normal transform")
    val slopes = decoder.calls("GetParallaxSlopeNormal")
    val tangentInput = if (slopes.isEmpty()) mapped else {
        val slope = slopes.unique("parallax slope")
        val beforeTransform = mapped.blockStatements.takeWhile { !it.contains(mapped) }
        val guard = beforeTransform.filter { it.contains(slope) }.unique("parallax slope guard")
        require(guard.assignmentValues("normalM").single().references("slopeNormal").size == 1)
        requireNotNull(guard.condition)
    }
    tangentInput.before("""
        he_Surface = ${evaluate("texCoordM", "he_Texel")};
        if (he_Surface.alpha < he_Surface.cutoff) discard;
        color = vec4(sqrt(max(he_Surface.baseColor, vec3(0.0))), he_Surface.alpha);
        normalM = he_Surface.normal;
    """.trimIndent())
    val specular = decoder.localInitializers("specularMap").unique("entity specular sample")
    require(specular.references("specular").size == 1)
    val masks = decoder.assignmentValues("materialMask").filter { it.references("specularMap").size == 1 }
    require(masks.size in 1..2 && masks.all { it.references("OSIEBCA").size == 1 }) { "Unknown reflection mask encoder" }
    val metallic = "clamp(he_Surface.metallic, 0.0, 1.0)"
    val reflectance = if (masks.size == 2) "mix(0.04, 1.0, $metallic)" else metallic
    val smoothness = if (unlit) "0.0" else "1.0 - clamp(he_Surface.roughness, 0.0, 1.0)"
    specular.replace("vec4($smoothness, $reflectance, 0.0, 1.0)")
    call.after("""
        emission = 0.0;
        color.rgb *= sqrt(clamp(he_Surface.occlusion, 0.0, 1.0));
    """.trimIndent())
    finishComplementary(light, unlit)
}

internal fun GlslStage.finishComplementary(light: GlslCall, unlit: Boolean) {
    if (unlit) light.before("vec3 he_Unlit = color.rgb;")
    val lit = if (unlit) "he_Unlit" else "color.rgb"
    val radiance = modelRadiance(light, "normalM", unlit)
    light.after("color.rgb = sqrt(max($lit * $lit + $radiance, vec3(0.0)));")
}

/** Defer coverage until after parallax. Only replace the alpha test that guards this material decoder. */
internal fun GlslFunction.deferEntityCoverage(decoder: GlslCall) {
    val guard = decoder.thresholds().filter { test ->
        test.minimum in 0.0..1.0 && (test.value.isMember("color", "a") || test.value.referenceName == "alphaCheck")
    }.unique("entity alpha test")
    if (guard.value.referenceName == "alphaCheck") {
        require(localInitializers("alphaCheck").unique("entity coverage").isMember("color", "a")) {
            "The host derives coverage from an unknown channel"
        }
    }
    guard.condition.replace("true")
}
