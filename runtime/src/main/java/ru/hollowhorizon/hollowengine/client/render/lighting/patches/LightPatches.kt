package ru.hollowhorizon.hollowengine.client.render.lighting.patches

import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderInput
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderPatch
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.declare
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage

internal const val LIGHT_COUNT = "he_LightCount"
internal const val LIGHT_POSITION_RADIUS = "he_LightPositionRadius"
internal const val LIGHT_DIRECTION_INNER = "he_LightDirectionInner"
internal const val LIGHT_COLOR_OUTER = "he_LightColorOuter"
internal const val WORLD_LIGHTING = "hollowengine:world_lighting"

private val localLightsSource by lazy { readModule("local_lights") }
private val lightmapSource by lazy { readModule("lightmap") }

private fun readModule(name: String): String {
    val path = "/assets/hollowengine/shaders/lighting/$name.glsl"
    return requireNotNull(ShaderPatch::class.java.getResourceAsStream(path)) { "Missing lighting module $path" }
        .bufferedReader().use { it.readText() }
}

internal fun GlslStage.declareLocalLights(inputs: Array<ShaderInput>) {
    declare(*inputs)
    declare(localLightsSource)
}

internal fun GlslStage.declareLightmap(inputs: Array<ShaderInput>) {
    declareLocalLights(inputs)
    declare(lightmapSource)
}
