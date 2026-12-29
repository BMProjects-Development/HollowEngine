package ru.hollowhorizon.hollowengine.client.render.lighting.shadow.terrain

import io.github.douira.glsl_transformer.ast.node.expression.LiteralExpression
import io.github.douira.glsl_transformer.ast.node.expression.binary.EqualityExpression
import io.github.douira.glsl_transformer.ast.node.expression.unary.MemberAccessExpression
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import it.unimi.dsi.fastutil.ints.IntSet
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderBackend
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderStage.VERTEX
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.shaderPatch

internal const val TERRAIN_SHADOW = "hollowengine:terrain_shadow"

/** Match pack material IDs, never Minecraft block IDs. Unknown selectors require conservative updates. */
internal fun GlslStage.waveMaterials(): IntSet? {
    val main = function("main")
    val bsl = main.calls("WavingBlocks").isNotEmpty()
    val wave = if (bsl) function("WavingBlocks", listOf("vec3", "float")) else function("DoWave", listOf("vec3", "int"))
    val selector = if (bsl) "mc_Entity" else wave.parameterNames.last()
    val ids = IntOpenHashSet()
    for (reference in wave.references(selector)) {
        val left = if (bsl) {
            val access = reference.expression.parent as? MemberAccessExpression ?: return null
            if (access.member.name != "x") return null
            access
        } else reference.expression
        val comparison = left.parent as? EqualityExpression ?: return null
        val right = if (comparison.left === left) comparison.right else comparison.left
        val literal = right as? LiteralExpression ?: return null
        ids.add(literal.number.toInt())
    }
    return ids.takeIf { it.isNotEmpty() }
}

/** A separate vertex stage reuses the pack's deformation without running its solar projection or voxel writes. */
internal val terrainShadowPatch = shaderPatch(TERRAIN_SHADOW, ShaderBackend.IRIS) {
    matches(TERRAIN_SHADOW in programs)
    program(TERRAIN_SHADOW, VERTEX) {
        val main = function("main")
        val wave = when {
            main.calls("WavingBlocks").isNotEmpty() -> {
                main.call("WavingBlocks", 2)
                function("WavingBlocks", listOf("vec3", "float"))
                require(hasDeclaration("vec4", "mc_midTexCoord"))
                "he_P = WavingBlocks(he_P, gl_MultiTexCoord0.t < mc_midTexCoord.t ? 1.0 : 0.0);"
            }
            main.calls("DoWave").isNotEmpty() -> {
                main.call("DoWave", 2)
                function("DoWave", listOf("vec3", "int"))
                function("GetLightMapCoordinates", emptyList())
                require(hasDeclaration("vec2", "lmCoord") && hasDeclaration("vec4", "mc_Entity"))
                "lmCoord = GetLightMapCoordinates(); DoWave(he_P, int(mc_Entity.x + 0.5));"
            }
            else -> {
                matches(false)
                return@program
            }
        }
        uniform("mat4", "he_DepthMatrix")
        uniform("vec3", "he_LightFromEye")
        declare(if (version < 130) "varying vec2 he_BlockUV;" else "out vec2 he_BlockUV;")
        main.body(
            """
            he_BlockUV = gl_MultiTexCoord0.xy;
            vec3 he_P = gl_Vertex.xyz + he_LightFromEye;
            $wave
            gl_Position = he_DepthMatrix * vec4(he_P - he_LightFromEye, 1.0);
            """.trimIndent(),
        )
    }
}
