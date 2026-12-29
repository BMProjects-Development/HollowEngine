package ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr

import ru.hollowhorizon.hollowengine.client.render.lighting.patches.*
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.*
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.shaderSource

/** Replace the world's local light term in this model variant only. The pack still
 * owns sun visibility, shadows and deferred reflections. Return radiance before the host's encoding. */
internal fun GlslStage.modelRadiance(light: GlslCall, mappedNormal: String, unlit: Boolean): String {
    val emission = "he_Surface.emission"
    if (functions("he_LocalLighting").isEmpty()) return emission

    val lighting = function(light.name)
    val position = lighting.parameterNames.indexOf("viewPos")
    require(light.arguments.getOrNull(position)?.referenceName == "viewPos")
    val highlights = functions(PACK_LIGHTING).isNotEmpty()
    val receiver = if (highlights) {
        require(calls("he_LocalLighting").isEmpty())
        val assignment = function("main").assignmentValues(PACK_DIFFUSE).unique("local illumination")
        require(assignment.isCall(PACK_LIGHTING, 6))
        val evaluation = call(PACK_LIGHTING)
        require(evaluation.arguments.last().referenceName == PACK_SPECULAR)
        assignment.removeAssignment()
        evaluation.arguments.first()
    } else {
        val diffuse = lighting.call("he_LocalLighting", 2)
        require(calls("he_LocalLighting").size == 1)
        diffuse.replace("vec3(0.0)")
        diffuse.arguments.first()
    }
    val decals = function("main").calls("he_Decals").singleOrNull()
    if (unlit) {
        decals?.replace("he_NoDecals()")
        return emission
    }
    if (decals != null) {
        light.before("""
            he_Surface.baseColor = he_DecalLitBase(he_Layers, he_Surface.baseColor);
            vec2 he_Changes = he_DecalSurface(he_Layers, vec2(he_Surface.roughness, he_Surface.metallic));
            he_Surface.roughness = he_Changes.x;
            he_Surface.metallic = he_Changes.y;
            he_Surface.emission *= 1.0 - he_Layers.base.a;
        """.trimIndent())
    }
    if (receiver.referenceName == RECEIVER_POSITION) {
        require(hasDeclaration("vec3", RECEIVER_POSITION))
    } else {
        require(receiver.call("he_PackViewPosition", 1).arguments.single().referenceName == "viewPos")
    }
    val receiverPosition = receiver.source
    require(hasDeclaration("int", LIGHT_COUNT))
    function("he_ShadowReceiver", listOf("vec3", "vec3"))
    function("he_LightRadiance", listOf("int", "vec3", "vec3", "HeLightReceiver", "vec3", "float"))
    declare(if (highlights) Principled.surfaceBrdf else Principled.brdf, GlslPlacement.BEFORE_MAIN)
    declare(shaderSource("lighting/local_brdf.glsl"), GlslPlacement.BEFORE_MAIN)
    val brdf = "he_LocalBrdf(he_Surface, $mappedNormal, -viewPos, $receiverPosition)"
    return if (decals == null) "$emission + $brdf" else "$emission + $brdf * (1.0 - he_Layers.unlit)"
}
