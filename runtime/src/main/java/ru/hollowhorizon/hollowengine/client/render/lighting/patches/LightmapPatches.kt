package ru.hollowhorizon.hollowengine.client.render.lighting.patches

import org.lwjgl.opengl.GL33.glGetFragDataLocation
import ru.hollowhorizon.hollowengine.client.render.lighting.localLights
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.GLTF_ENTITY
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderInput
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderStage.FRAGMENT
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderStage.VERTEX
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderBackend
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderPatchScope
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.unique
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.shaderPatch
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxGlow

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
    val lightInputs = localLights()
    decalBloom()
    for (id in selected) {
        val separateLightmap = stage(id, FRAGMENT).hasDeclaration("vec4", "lightMapColor")
        program(id, VERTEX) {
            require(version >= 150 && hasDeclaration("vec3", "Normal") && hasDeclaration("vec3", "Position"))
            require(hasDeclaration("vec4", "lightMapColor") == separateLightmap)
            declare("out vec3 he_ViewPosition; out vec3 he_ViewNormal;")
            val name = id.substringAfter(':')
            val main = function("main")
            require(hasDeclaration("mat4", "ModelViewMat") && hasDeclaration("mat4", "ProjMat"))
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
                he_ViewNormal = mat3(
                    cross(he_Linear[1], he_Linear[2]),
                    cross(he_Linear[2], he_Linear[0]),
                    cross(he_Linear[0], he_Linear[1])
                ) * Normal;
                if (determinant(mat2(ProjMat)) < 0.0) he_ViewNormal = -he_ViewNormal;
            """.trimIndent())
            passTint("Color")
        }
        program(id, FRAGMENT) {
            require(version >= 150)
            declare("in vec3 he_ViewNormal;")
            lightmap(lightInputs, "gl_FrontFacing ? he_ViewNormal : -he_ViewNormal", separateLightmap)
        }
    }
}

internal val sodiumLighting = shaderPatch("hollowengine:sodium_lighting", ShaderBackend.SODIUM, provides = setOf(WORLD_LIGHTING)) {
    val name = "sodium:chunk_shader"
    matches(name in programs)
    val lightInputs = localLights()
    decalBloom()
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
        lightmap(lightInputs, "cross(dFdx(he_ViewPosition), dFdy(he_ViewPosition))", false, "v_Color")
    }
}

private fun GlslStage.passTint(attribute: String) {
    require(hasDeclaration("vec4", attribute))
    declare("out vec3 he_Tint;")
    function("main").append("he_Tint = $attribute.rgb;")
}

/** Runs after localLights has prepared the visible material channels for this view. */
private fun ShaderPatchScope.decalBloom() = onLink { bindings ->
    if (glGetFragDataLocation(bindings.program, "he_Emission") == 1) VfxGlow.decalOutput() else null
}

private fun GlslStage.lightmap(lightInputs: Array<ShaderInput>, normal: String, separate: Boolean, vertexColor: String = "vertexColor") {
    val input = if (separate) "lightMapColor" else vertexColor
    require(hasDeclaration("vec4", input))
    val main = function("main")
    val reference = main.references(input).unique("fragment read of $input")
    declareLightmap(lightInputs)
    declare("in vec3 he_ViewPosition; in vec3 he_Tint;")
    val texture = main.localInitializers("color").unique("surface color").call("texture")
    texture.before("""
        vec4 he_Diffuse = ${texture.source};
        HeDecals he_Layers = he_Decals(he_ViewPosition);
        he_Diffuse.rgb = he_DecalSrgb(he_Layers, he_Diffuse.rgb);
    """.trimIndent())
    texture.replace("he_Diffuse")
    val albedo = if (separate) {
        require(hasDeclaration("vec4", "ColorModulator") && hasDeclaration("vec4", "overlayColor"))
        require(main.call("linear_fog").arguments.first().referenceName == "color")
        "mix(overlayColor.rgb, he_Diffuse.rgb * he_Tint * ColorModulator.rgb, overlayColor.a)"
    } else "he_Diffuse.rgb * he_Tint"
    reference.after("""
        color = he_LitInput(color, $albedo, he_ViewPosition, $normal, he_Layers);
    """.trimIndent())
    if (!hasSingleOutput("fragColor") || !hasDeclaration("vec4", "fragColor")) return
    declare("""
        #extension GL_ARB_explicit_attrib_location : require
        layout(location = 1) out vec4 he_Emission;
    """.trimIndent())
    val emission = "vec4(he_Layers.emission, fragColor.a)"
    val fog = main.calls("linear_fog").singleOrNull() ?: main.calls("_linearFog").singleOrNull()
    val args = fog?.arguments
    val visible = if (fog != null && args != null && args.size == 5 && args.drop(1).all { it.referenceName != null }) {
        val position = if (fog.name == "linear_fog") 4 else 2
        val tail = (1..4).joinToString(", ") {
            val name = args[it].referenceName
            if (it == position) "vec4(0.0, 0.0, 0.0, $name.a)" else checkNotNull(name)
        }
        "${fog.name}($emission, $tail)"
    } else emission
    main.append("he_Emission = $visible;")
}
