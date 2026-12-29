package ru.hollowhorizon.hollowengine.client.render.lighting.patches

import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderBackend
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.*
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.shaderPatch
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.shaderSource

internal const val PACK_LIGHTING = "he_PackLighting"
internal const val PACK_DIFFUSE = "he_PackDiffuse"
internal const val PACK_SPECULAR = "he_PackSpecular"

/** Keep diffuse lighting as a complete fallback for unknown materials or driver link failures. */
internal val packHighlights = shaderPatch(
    "hollowengine:local_highlights", ShaderBackend.IRIS,
    requires = setOf(directLighting.id),
    provides = setOf(WORLD_LIGHTING, localLighting.id),
    supersedes = setOf(localLighting.id),
) {
    applyLocalLighting { program, site, position ->
        val stage = site.stage
        val main = stage.function("main", emptyList())
        val water = program == "gbuffers_water"
        val inputs = when {
            main.calls("DoLighting").isNotEmpty() -> stage.complementaryInputs(main, water)
            main.calls("GetLighting").isNotEmpty() -> main.bslInputs(water)
            else -> error("Unknown material inputs in $program")
        }
        stage.declare("vec3 $PACK_DIFFUSE = vec3(0.0); vec3 $PACK_SPECULAR = vec3(0.0);")
        stage.declare(shaderSource("lighting/ggx.glsl"), GlslPlacement.BEFORE_MAIN)
        stage.declare(shaderSource("lighting/pack_lighting.glsl"), GlslPlacement.BEFORE_MAIN)
        inputs.call.before(
            "$PACK_DIFFUSE = $PACK_LIGHTING($position, ${inputs.normal}, ${inputs.roughness}, " +
                "${inputs.reflectance}, (${inputs.strength}) * (1.0 - he_Layers.unlit), $PACK_SPECULAR);"
        )
        site.contribute(PACK_DIFFUSE)
    }
}

private data class HighlightInputs(
    val call: GlslCall, val normal: String, val roughness: String, val reflectance: String, val strength: String,
)

private fun GlslStage.complementaryInputs(main: GlslFunction, water: Boolean): HighlightInputs {
    val lighting = function("DoLighting")
    val call = main.call("DoLighting")
    require(call.arguments.first().referenceName == "color")
    for (name in listOf("normalM", "smoothnessG", "highlightMult")) {
        val index = lighting.parameterNames.indexOf(name)
        require(call.arguments.getOrNull(index)?.referenceName == name) { "Missing material input $name" }
    }
    val combine = "if (any(greaterThan($PACK_SPECULAR, vec3(0.0)))) " +
        "color.rgb = sqrt(max(color.rgb * color.rgb + $PACK_SPECULAR, vec3(0.0)));"
    var strength = "highlightMult"
    if (water) {
        val waterAlpha = main.assignmentValues("color", "a").filter {
            it.isCall("mix", 3) && it.references("fresnel4").size == 1
        }.singleOrNull()
        if (waterAlpha != null) {
            main.prepend("bool he_Water = false;")
            waterAlpha.after("he_Water = true;")
            strength = "he_Water ? 1.0 : highlightMult"
        }
        main.call("DoFog").before(combine)
    } else {
        lighting.localInitializers("finalDiffuse").unique("diffuse lighting").blockStatements
            .mapNotNull { it.addend("color", "rgb") }.filter { it.referenceName == "lightHighlight" }
            .unique("specular highlight").after(combine)
    }
    return HighlightInputs(call, "normalM", "1.35 - sqrt(clamp(smoothnessG * 0.9 + 0.1, 0.0, 1.0))",
        "vec3(0.05)", strength)
}

private fun GlslFunction.bslInputs(water: Boolean): HighlightInputs {
    val call = call("GetLighting")
    require(call.arguments.first().isMember("albedo", "rgb"))
    localInitializers("newNormal").unique("mapped normal")
    localInitializers("smoothness").unique("smoothness")
    val inputs = call.blockStatements.takeWhile { !it.contains(call) }.flatMap { it.declarations }.toSet()
    require("baseReflectance" in inputs)
    var reflectance = "baseReflectance"
    if ("rawAlbedo" in inputs) {
        require(inputs.containsAll(listOf("f0", "metalness")))
        val values = assignmentValues("baseReflectance")
        reflectance = values.filter {
            it.isCall("mix", 3) && it.references("rawAlbedo").size == 1 && it.references("metalness").size == 1
        }.unique("base reflectance").source
        if (values.any { it.isCall("GetMetalCol", 1) }) {
            reflectance = "(f0 >= 0.9 && f0 < 1.0 ? GetMetalCol(f0) : $reflectance)"
        }
    }
    var roughness = "1.0 - smoothness"
    if (water) {
        require(inputs.containsAll(listOf("water", "translucent", "glass")))
        val dielectric = "(water > 0.5 || (translucent + glass > 0.5 && albedo.a < 0.95))"
        roughness = "$dielectric ? 0.1 : $roughness"
        reflectance = "$dielectric ? vec3(0.02) : $reflectance"
        call("Fog").before("albedo.rgb += $PACK_SPECULAR;")
    } else {
        val attenuation = assignmentValues("albedo", "rgb").filter {
            it.references("fresnel3").isNotEmpty() && it.references("metalness").isNotEmpty()
        }
        val diffuse = if (attenuation.isEmpty()) call else attenuation.unique("Fresnel attenuation")
        diffuse.after("albedo.rgb += $PACK_SPECULAR;")
    }
    return HighlightInputs(call, "newNormal", roughness, reflectance, "1.0")
}
