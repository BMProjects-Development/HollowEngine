package ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr

import ru.hollowhorizon.hollowengine.client.render.lighting.patches.LIGHT_COUNT
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslCall
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslPlacement
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.shaderSource

/** Replace the world's diffuse-only local light term in this model variant only. The pack still
 * owns sun visibility, shadows and deferred reflections. Return radiance before the host's encoding. */
internal fun GlslStage.modelRadiance(light: GlslCall, mappedNormal: String, unlit: Boolean): String {
    val emission = "he_Surface.emission"
    if (unlit || functions("he_LocalLighting").isEmpty()) return emission

    val lighting = function(light.name)
    val position = lighting.parameterNames.indexOf("viewPos")
    require(light.arguments.getOrNull(position)?.referenceName == "viewPos")
    val diffuse = lighting.call("he_LocalLighting", 2)
    require(calls("he_LocalLighting").size == 1 && diffuse.arguments.first().referenceName == "viewPos")
    require(hasDeclaration("int", LIGHT_COUNT))
    function("he_LightRadiance", listOf("int", "vec3", "vec3", "float"))
    diffuse.replace("vec3(0.0)")
    declare(Principled.brdf, GlslPlacement.BEFORE_MAIN)
    declare(shaderSource("lighting/local_brdf.glsl"), GlslPlacement.BEFORE_MAIN)
    return "$emission + he_LocalBrdf(he_Surface, $mappedNormal, -viewPos, viewPos)"
}
