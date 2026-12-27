package ru.hollowhorizon.hollowengine.client.render.lighting.patches

import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderInput
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.shaderSource
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.declare
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage

internal const val LIGHT_COUNT = "he_LightCount"
internal const val LIGHT_POSITION_RADIUS = "he_LightPositionRadius"
internal const val LIGHT_DIRECTION_INNER = "he_LightDirectionInner"
internal const val LIGHT_COLOR_OUTER = "he_LightColorOuter"
internal const val WORLD_LIGHTING = "hollowengine:world_lighting"

internal fun GlslStage.declareLocalLights(inputs: Array<ShaderInput>) {
    declare(*inputs)
    declare(shaderSource("lighting/local_lights.glsl"))
}

internal fun GlslStage.declareLightmap(inputs: Array<ShaderInput>) {
    declareLocalLights(inputs)
    declare(shaderSource("lighting/lightmap.glsl"))
}
