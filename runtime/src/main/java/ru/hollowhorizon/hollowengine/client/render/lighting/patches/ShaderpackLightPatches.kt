package ru.hollowhorizon.hollowengine.client.render.lighting.patches

import ru.hollowhorizon.hollowengine.client.render.lighting.localLights
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderBackend
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderExtension
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderPatchScope
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderStage.FRAGMENT
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderStage.GEOMETRY
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderStage.TESS_CONTROL
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderStage.TESS_EVALUATION
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderStage.VERTEX
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslExpression
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslFunction
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.unique
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.shaderPatch
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.shaderSource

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
    applyLocalLighting { _, site, receiver ->
        site.contribute("he_LocalLighting($receiver, ${site.viewNormal})")
    }
}

internal fun ShaderPatchScope.applyLocalLighting(contribute: (String, DirectLightingSite, String) -> Unit) {
    val lightInputs = localLights()
    val sites = extension(directLighting)
    require(sites.isNotEmpty()) { "No direct lighting sites" }
    for ((program, site) in sites) {
        site.stage.declareLocalLights(lightInputs)
        val receiver = receiverPosition(program, site.stage) ?: run {
            site.stage.declare(shaderSource("lighting/pack_position.glsl"))
            "he_PackViewPosition(${site.viewPosition})"
        }
        site.stage.projectDecals(program, receiver)
        contribute(program, site, receiver)
    }
}

internal const val RECEIVER_POSITION = "he_ReceiverVS"

/** Interpolate the deformed surface before projection and jitter. A reconstructed screen ray can miss its own plane. */
private fun ShaderPatchScope.receiverPosition(program: String, fragment: GlslStage): String? {
    if (!hasStage(program, VERTEX) || hasStage(program, GEOMETRY) ||
        hasStage(program, TESS_CONTROL) || hasStage(program, TESS_EVALUATION)) return null
    val vertex = stage(program, VERTEX)
    val clip = vertex.function("main", emptyList()).assignmentValues("gl_Position").singleOrNull() ?: return null
    val position = when {
        clip.isProduct("gl_ProjectionMatrix", "gbufferModelView", "position") -> "gbufferModelView * position"
        clip.isCall("ftransform", 0) -> "gl_ModelViewMatrix * gl_Vertex"
        else -> return null
    }
    vertex.varyingTo(fragment, "vec3", RECEIVER_POSITION)
    clip.before("$RECEIVER_POSITION = ($position).xyz;")
    return RECEIVER_POSITION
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
