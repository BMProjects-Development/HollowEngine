package ru.hollowhorizon.hollowengine.client.shadergraph

import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderPinType.*

internal val postNodes = listOf(
    shaderNode("hollowengine:texture/gaussian", ShaderNodeCategory.TEXTURE) {
        group("scene")
        fragmentOnly()
        reads(ShaderInput.SOURCE, ShaderInput.LOGICAL_SIZE, ShaderInput.RESOLUTION)
        uses(ShaderLibrary.GAUSSIAN)
        val uv = input("UV", type = VEC2, fallback = ShaderInput.UV)
        val radius = input("Radius", 4f, type = FLOAT)
        val axis = input("Direction", 1f, 0f, type = VEC2)
        output("RGBA", VEC4) { "sg_gaussian(${uv.code}, ${radius.code}, ${axis.code}, LogicalSize, SourceSize)" }
        output("RGB", VEC3) { "${output("RGBA")}.rgb" }
        output("A", FLOAT) { "${output("RGBA")}.a" }
    },
    shaderNode("hollowengine:uv/linear_gradient", ShaderNodeCategory.UV) {
        fragmentOnly()
        uses(ShaderLibrary.LINEAR_PROFILE)
        val uv = input("UV", type = VEC2, fallback = ShaderInput.UV)
        val angle = input("Angle", 180f, type = FLOAT)
        val size = input("Size", type = VEC2, fallback = ShaderInput.LOGICAL_SIZE)
        output("T", FLOAT) { "sg_gradient_position(${uv.code}, ${angle.code}, ${size.code})" }
    },
    shaderNode("hollowengine:texture/profile", ShaderNodeCategory.TEXTURE) {
        fragmentOnly()
        uses(ShaderLibrary.LINEAR_PROFILE)
        val profile = input("Profile", type = TEXTURE)
        val count = input("Count", -1f, type = FLOAT)
        val t = input("T", 0f, type = FLOAT)
        output("Out", FLOAT) { "sg_profile(${profile.code}, ${count.code}, ${t.code})" }
    },
)
