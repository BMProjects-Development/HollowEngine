package ru.hollowhorizon.hollowengine.client.render.lighting.patches

import ru.hollowhorizon.hollowengine.client.render.lighting.localLights
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.GLTF_ENTITY
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderStage.FRAGMENT
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderStage.VERTEX
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderBackend
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.unique
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.shaderPatch

private val terrain = setOf(
    "rendertype_solid", "rendertype_cutout", "rendertype_cutout_mipped", "rendertype_translucent",
    "rendertype_tripwire",
)

internal val vanillaLightPrograms = terrain + setOf(
    "rendertype_entity_solid", "rendertype_entity_cutout", "rendertype_entity_cutout_no_cull",
    "rendertype_entity_cutout_no_cull_z_offset", "rendertype_entity_smooth_cutout", "rendertype_entity_no_outline",
    "rendertype_entity_translucent", "rendertype_entity_translucent_cull", "rendertype_entity_decal",
    "rendertype_armor_cutout_no_cull", "rendertype_item_entity_translucent_cull", "rendertype_translucent_moving_block",
)

private fun isLitProgram(id: String): Boolean =
    id == GLTF_ENTITY || id.removePrefix("minecraft:") in vanillaLightPrograms

internal val vanillaLighting = shaderPatch(
    "hollowengine:vanilla_lighting",
    ShaderBackend.VANILLA,
    provides = setOf(WORLD_LIGHTING),
) {
    val selected = programs.filter(::isLitProgram)
    matches(selected.isNotEmpty())
    val capacity = localLights()
    for (id in selected) {
        val separateLightmap = stage(id, FRAGMENT).hasDeclaration("vec4", "lightMapColor")
        program(id, VERTEX) {
            require(version >= 150 && hasDeclaration("vec3", "Normal") && hasDeclaration("vec3", "Position"))
            require(hasDeclaration("vec4", "lightMapColor") == separateLightmap)
            declare("out vec3 he_ViewPosition; out vec3 he_ViewNormal;")
            val name = id.substringAfter(':')
            val main = function("main")
            require(hasDeclaration("mat4", "ModelViewMat"))
            val viewPosition = when {
                id == GLTF_ENTITY -> {
                    val position = main.localInitializers("viewPosition").unique("model view position")
                    require(position.references("ModelViewMat").size == 1 && position.references("Position").size == 1)
                    "viewPosition"
                }
                name in terrain -> {
                    val pos = main.localInitializers("pos").unique("chunk position")
                    require(pos.references("ChunkOffset").size == 1 && pos.references("Position").size == 1)
                    "(ModelViewMat * vec4(pos, 1.0)).xyz"
                }
                else -> "(ModelViewMat * vec4(Position, 1.0)).xyz"
            }

            main.append("""
                he_ViewPosition = $viewPosition;
                mat3 he_Linear = mat3(ModelViewMat);
                he_ViewNormal = determinant(he_Linear) != 0.0
                    ? transpose(inverse(he_Linear)) * Normal : vec3(0.0);
            """.trimIndent())
            if (!separateLightmap) passTint("Color")
        }
        program(id, FRAGMENT) {
            require(version >= 150)
            declare("in vec3 he_ViewNormal;")
            lightmap(capacity, "gl_FrontFacing ? he_ViewNormal : -he_ViewNormal", separateLightmap)
        }
    }
}

internal val sodiumLighting = shaderPatch("hollowengine:sodium_lighting", ShaderBackend.SODIUM, provides = setOf(WORLD_LIGHTING)) {
    val name = "sodium:chunk_shader"
    matches(name in programs)
    val capacity = localLights()
    program(name, VERTEX) {
        require(version >= 330 && hasDeclaration("mat4", "u_ModelViewMatrix"))
        val main = function("main")
        main.call("_vert_init", 0)
        val position = main.localInitializers("position").unique("decoded chunk position")
        require(position.references("_vert_position").size == 1 && position.references("translation").size == 1)
        declare("out vec3 he_ViewPosition;")
        main.append("he_ViewPosition = (u_ModelViewMatrix * vec4(position, 1.0)).xyz;")
        passTint("_vert_color")
    }
    program(name, FRAGMENT) {
        require(version >= 330)
        lightmap(capacity, "cross(dFdx(he_ViewPosition), dFdy(he_ViewPosition))", false, "v_Color")
    }
}

private fun GlslStage.passTint(attribute: String) {
    require(hasDeclaration("vec4", attribute))
    declare("out vec3 he_Tint;")
    function("main").append("he_Tint = $attribute.rgb;")
}

private fun GlslStage.lightmap(capacity: Int, normal: String, separate: Boolean, vertexColor: String = "vertexColor") {
    val input = if (separate) "lightMapColor" else vertexColor
    require(hasDeclaration("vec4", input))
    val reference = function("main").references(input).unique("fragment read of $input")
    declareLightmap(capacity)
    declare("in vec3 he_ViewPosition;")
    if (!separate) declare("in vec3 he_Tint;")
    val tint = if (separate) "vec3(1.0)" else "he_Tint"
    reference.replace("he_LitInput($input, $tint, he_ViewPosition, $normal)")
}
