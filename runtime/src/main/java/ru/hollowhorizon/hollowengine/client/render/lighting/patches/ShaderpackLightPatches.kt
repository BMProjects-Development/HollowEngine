package ru.hollowhorizon.hollowengine.client.render.lighting.patches

import ru.hollowhorizon.hollowengine.client.render.lighting.localLights
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderExtension
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderStage.FRAGMENT
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderBackend
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslExpression
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslFunction
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.unique
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.shaderPatch

/** A validated insertion at the host's diffuse accumulator, before AO, fog and exposure. */
class DirectLightingSite(
    val stage: GlslStage,
    val viewPosition: String,
    val viewNormal: String,
    private val irradiance: GlslExpression,
) {
    fun contribute(expression: String) = irradiance.replace("(${irradiance.source}) + ($expression)")
}

val directLighting = ShaderExtension<Map<String, DirectLightingSite>>("hollowengine:direct_lighting")

internal val localLighting = shaderPatch(
    "hollowengine:local_lighting", ShaderBackend.IRIS,
    requires = setOf(directLighting.id),
    provides = setOf(WORLD_LIGHTING),
) {
    val lightInputs = localLights()
    val sites = extension(directLighting)
    require(sites.isNotEmpty()) { "No direct lighting sites" }
    for (site in sites.values) {
        site.stage.declareLocalLights(lightInputs)
        site.contribute("he_LocalLighting(${site.viewPosition}, ${site.viewNormal})")
    }
}

private const val TERRAIN = "gbuffers_terrain"
private val required = setOf(TERRAIN, "gbuffers_block", "gbuffers_entities")
private val surfaces = required + setOf(
    "gbuffers_terrain_solid", "gbuffers_terrain_cutout",
    "gbuffers_water", "gbuffers_block_translucent", "gbuffers_entities_translucent",
)

internal val complementaryLighting = packLighting(
    "hollowengine:complementary_lighting", "DoLighting", "normalM",
) {
    val diffuse = localInitializers("finalDiffuse").unique("final diffuse lighting expression")
    require(diffuse.references("sceneLighting").size == 1 && diffuse.references("vanillaAO").size == 1)
    diffuse
}

internal val bslLighting = packLighting("hollowengine:bsl_lighting", "GetLighting", "normal") {
    calls("max").filter { it.arguments.size == 2 }
        .map { it.arguments.first() }
        .filter { it.references("sceneLighting").size == 1 && it.references("emissiveLighting").size == 1 }
        .unique("clamped diffuse lighting expression")
}

/** Match the pack's lighting contract across the entire program set, including optional translucent stages. */
private fun packLighting(
    id: String,
    functionName: String,
    normal: String,
    diffuse: GlslFunction.() -> GlslExpression,
) = shaderPatch(id, ShaderBackend.IRIS, provides = setOf(directLighting.id)) {
    matches(hasStage(TERRAIN, FRAGMENT))
    val terrain = stage(TERRAIN, FRAGMENT)
    matches(terrain.functions(functionName).isNotEmpty())
    require(programs.containsAll(required)) { "Missing lighting programs ${required - programs}" }

    expose(directLighting) {
        programs.intersect(surfaces).associateWith { name ->
            val stage = stage(name, FRAGMENT)
            with(stage) {
                val lighting = function(functionName)
                require(lighting.returnType == "void")
                val call = function("main").call(functionName)
                require(call.arguments.size == lighting.parameterNames.size)
                for (input in listOf("viewPos", normal)) {
                    val index = lighting.parameterNames.indexOf(input)
                    require(index >= 0 && lighting.parameterTypes[index] == "vec3" && call.arguments[index].referenceName == input) {
                        "Expected the view-space vec3 $input in $functionName"
                    }
                }
                lighting.localInitializers("blockLighting").unique("block lighting accumulator")
                val block = lighting.diffuse().references("blockLighting").unique("block lighting contribution")
                DirectLightingSite(stage, "viewPos", normal, block)
            }
        }
    }
}
