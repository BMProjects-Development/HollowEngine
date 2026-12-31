package ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr

import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.*

/** Only the dedicated model program substitutes its material for the entity and item ID tables. */
internal fun GlslStage.integratedMaterial(main: GlslFunction, evaluate: (String, String) -> String, unlit: Boolean) {
    val light = main.call("DoLighting")
    val lighting = function("DoLighting")
    lighting.requireIntegratedLighting(light)
    val color = main.localInitializers("color").unique("entity albedo")
    color.requireSample(COMPLEMENTARY, "texCoord")
    require(main.localInitializers("normalM").unique("entity normal").referenceName == "normal")
    require(main.localInitializers("materialMask").unique("entity mask").isScaled("OSIEBCA", 254.0))
    main.localInitializers("smoothnessD").unique("reflection smoothness")
    main.references("smoothnessD").filter {
        val output = it.statement
        output.references("gl_FragData").size == 1 && output.references("materialMask").size == 1 &&
                output.references("skyLightFactor").size == 1
    }.unique("integrated reflection output")

    val overlay = main.calls("mix").filter {
        val args = it.arguments
        args.size == 3 && args[0].isMember("color", "rgb") && args[1].isMember("entityColor", "rgb") &&
                args[2].isMember("entityColor", "a")
    }.unique("entity color overlay")
    val block = light.blockStatements
    val overlayIndex = block.indexOfFirst { it.contains(overlay) }
    val lightIndex = block.indexOfFirst { it.contains(light) }
    require(overlayIndex in 0 until lightIndex) { "Expected entity overlay before lighting" }
    val shading = block.subList(overlayIndex + 1, lightIndex)
    val facing = shading.flatMap { it.assignmentValues("normalM") }.filter {
        it.references("gl_FrontFacing").size == 1 && it.references("normalM").size == 2
    }.unique("entity normal orientation")
    val geometry = shading.filter { "geoNormal" in it.declarations }.unique("entity geometry").initializer("geoNormal")
    require(geometry.referenceName == "normalM")
    val recolor = block.getOrNull(lightIndex + 1)
    require(recolor != null && recolor.addend("color", "rgb")?.referenceName == "maRecolor") {
        "Unknown integrated item recoloring"
    }
    val mask = block.take(overlayIndex).removeIntegratedDecoder()
    recolor.remove()
    main.deferEntityCoverage(light)

    declare("HeSurface he_Surface;")
    color.after("he_Surface = ${evaluate("texCoord", "color")};")
    if (!unlit) {
        require(hasDeclaration("vec3", "normal") && hasDeclaration("vec3", "upVec"))
        require(hasDeclaration("float", "NdotU") && hasDeclaration("float", "NdotUmax0"))
        declare(mappedNormal, GlslPlacement.BEFORE_MAIN)
        facing.after("NdotU = dot(normalM, upVec); NdotUmax0 = max(NdotU, 0.0);")
        geometry.replace("gl_FrontFacing ? normal : -normal")
        lighting.tintIntegratedHighlight()
    }

    mask.before("""
        color = vec4(sqrt(max(he_Surface.baseColor, vec3(0.0))), he_Surface.alpha);
        ${if (unlit) unlitInputs else integratedInputs}
        if (he_Surface.alpha < he_Surface.cutoff) discard;
    """.trimIndent())
    finishComplementary(light, unlit)
}

/** The mask encoder remains in the host, including the offset into its entity range. */
private fun List<GlslStatement>.removeIntegratedDecoder(): GlslExpression {
    val properties = filter { it.declarations.containsAll(listOf("smoothnessG", "highlightMult", "emission")) }
        .unique("integrated material inputs")
    val mask = filter {
        it.condition?.unequalTo("materialMask")?.isScaled("OSIEBCA", 254.0) == true && !it.hasElse &&
                it.trueBranch?.addend("materialMask")?.isScaled("OSIEBCA", 100.0) == true
    }.unique("integrated entity mask encoder")
    val start = indexOf(properties) + 1
    val end = indexOf(mask)
    require(start < end)
    val tables = subList(start, end).filterNot {
        it.declarations == listOf("lmCoordM") || it.declarations == listOf("shadowMult")
    }
    val selectors = tables.filter { it.condition != null }
    require(selectors.any { it.condition?.references("currentRenderedItemId")?.size == 1 })
    for (name in listOf("entityId", "smoothnessG", "smoothnessD", "highlightMult", "emission", "materialMask")) {
        require(selectors.any { it.references(name).isNotEmpty() }) { "Missing $name in integrated material tables" }
    }
    val declarations = setOf("maRecolor", "mat", "subsurfaceMode", "noDirectionalShading", "noVanillaAO", "centerShadowBias", "noPuddles")
    tables.filter { "maRecolor" in it.declarations }.unique("integrated item recoloring")
    for (statement in tables) {
        val condition = statement.condition
        if (condition == null) {
            require(statement.declarations.isNotEmpty() && declarations.containsAll(statement.declarations)) {
                "Unexpected statement in integrated material tables"
            }
        } else {
            require(condition.references("entityId").size == 1 || condition.references("currentRenderedItemId").size == 1)
            require(statement.references("gl_FragData").isEmpty() && statement.references("gl_FragDepth").isEmpty())
        }
        statement.remove()
    }
    val passes = mutableSetOf<String>()
    for (modifier in drop(end + 1)) {
        val call = modifier.calls().unique("integrated material modifier")
        val arguments = call.arguments.map { it.referenceName }
        val recognized = when (call.name) {
            "GenerateNormals" -> modifier.condition?.references("noGeneratedNormals")?.size == 1 && !modifier.hasElse &&
                    arguments == listOf("normalM", "colorP")
            "CoatTextures" -> arguments == listOf(null, "noiseFactor", "playerPos", null) &&
                    call.arguments.first().isMember("color", "rgb")
            "GetCustomEmissionForIPBR" -> modifier.assignmentValues("emission").size == 1 &&
                    (arguments == listOf("color", "glColor", "emission") || arguments == listOf("color", "emission"))
            else -> false
        }
        require(recognized && passes.add(call.name)) { "Unexpected integrated modifier ${call.name}" }
        modifier.remove()
    }
    return requireNotNull(mask.condition)
}

private fun GlslFunction.requireIntegratedLighting(light: GlslCall) {
    val parameters = buildList {
        addAll(listOf("color", "shadowMult", "playerPos", "viewPos", "lViewPos", "geoNormal", "normalM"))
        if ("dither" in parameterNames) add("dither")
        addAll(listOf("worldGeoNormal", "lightmap", "noSmoothLighting", "noDirectionalShading", "noVanillaAO"))
        addAll(listOf("centerShadowBias", "subsurfaceMode", "smoothnessG", "highlightMult", "emission"))
    }
    require(parameters == parameterNames && light.arguments.size == parameters.size) { "Unknown integrated lighting signature" }
    for ((name, argument) in parameters.zip(light.arguments)) {
        val expected = when (name) {
            "lightmap" -> "lmCoordM"
            "dither", "centerShadowBias", "subsurfaceMode" -> null
            "noDirectionalShading", "noVanillaAO" -> if ("dither" in parameters) name else null
            else -> name
        }
        require(argument.referenceName == expected) { "Unknown integrated lighting input $name" }
    }
}

private fun GlslFunction.tintIntegratedHighlight() {
    val diffuse = localInitializers("finalDiffuse").unique("integrated diffuse term")
    require(diffuse.references("sceneLighting").isNotEmpty() && diffuse.references("vanillaAO").isNotEmpty())
    val highlight = diffuse.blockStatements.mapNotNull { it.addend("color", "rgb") }
        .filter { it.referenceName == "lightHighlight" }.unique("integrated specular term")
    highlight.replace("""
        lightHighlight * mix(vec3(1.0), sqrt(max(he_Surface.baseColor, vec3(0.0))), clamp(he_Surface.metallic, 0.0, 1.0))
    """.trimIndent())
}

private const val unlitInputs = """
    smoothnessD = 0.0;
    smoothnessG = 0.0;
    highlightMult = 0.0;
    emission = 0.0;
"""

private const val integratedInputs = """
    normalM = he_MappedNormal(viewPos, texCoord, normal, he_Surface.normal);
    float he_Smooth = 1.0 - clamp(he_Surface.roughness, 0.0, 1.0);
    float he_Metal = clamp(he_Surface.metallic, 0.0, 1.0);
    smoothnessG = he_Smooth * he_Smooth;
    smoothnessD = smoothnessG;
    highlightMult = (1.0 + 2.5 * he_Smooth) * mix(0.52, 1.0, he_Metal);
    emission = 0.0;
    color.rgb *= sqrt(clamp(he_Surface.occlusion, 0.0, 1.0));
    if (he_Metal >= 0.5) materialMask = OSIEBCA;
"""
