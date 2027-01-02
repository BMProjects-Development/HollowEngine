package ru.hollowhorizon.hollowengine.client.shadergraph

import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderPinType.FLOAT
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderPinType.VEC3
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderPinType.VEC4
import ru.hollowhorizon.hollowengine.generated.Assets

/** LabPBR 1.3, sampled in linear data space. Roughness is perceptual, like the Principled input. */
internal val labPbr = shaderNode("hollowengine:texture/lab_pbr", ShaderNodeCategory.TEXTURE) {
    group("surface")
    icon(Assets.Hollowengine.Textures.Gui.Icons.Graph.TEXTURE_ID)
    val normal = input("Normal Map", 0.5f, 0.5f, 1f, 1f, type = VEC4)
    val specular = input("Specular Map", 0.5f, 0.04f, 0f, 1f, type = VEC4)
    output("Normal", VEC3) {
        val xy = "((${normal.code}.xy * 2.0 - 1.0) * vec2(1.0, -1.0))"
        "normalize(vec3($xy, sqrt(max(1.0 - dot($xy, $xy), 0.0))))"
    }
    output("Occlusion", FLOAT) { "${normal.code}.b" }
    output("Height", FLOAT) { "${normal.code}.a" }
    output("Roughness", FLOAT) { "1.0 - ${specular.code}.r" }
    output("Metallic", FLOAT) { "step(229.5, ${specular.code}.g * 255.0)" }
    output("Metal Code", FLOAT) { "floor(${specular.code}.g * 255.0 + 0.5) * ${output("Metallic")}" }
    output("F0", FLOAT) { "${specular.code}.g * (1.0 - ${output("Metallic")})" }
    output("Porosity", FLOAT) {
        val blue = "(${specular.code}.b * 255.0)"
        "$blue < 64.5 ? min($blue / 64.0, 1.0) : 0.0"
    }
    output("Subsurface", FLOAT) { "max(0.0, (${specular.code}.b * 255.0 - 65.0) / 190.0)" }
    output("Emission Strength", FLOAT) {
        val alpha = "(${specular.code}.a * 255.0)"
        "$alpha < 254.5 ? min($alpha / 254.0, 1.0) : 0.0"
    }
    preview(ShaderPreviewStyle.SIGNED)
}
