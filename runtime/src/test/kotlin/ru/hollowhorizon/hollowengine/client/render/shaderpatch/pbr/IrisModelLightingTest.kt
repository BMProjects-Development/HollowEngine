package ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr

import ru.hollowhorizon.hollowengine.client.render.lighting.patches.RECEIVER_POSITION
import ru.hollowhorizon.hollowengine.client.render.lighting.patches.bslLighting
import ru.hollowhorizon.hollowengine.client.render.lighting.patches.complementaryLighting
import ru.hollowhorizon.hollowengine.client.render.lighting.patches.localLighting
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.*
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IrisModelLightingTest {
    private val key = StageKey("model", ShaderStage.FRAGMENT)

    private fun patch(
        complementary: Boolean,
        unlit: Boolean = false,
        local: Boolean = true,
        extra: String = "",
        vertex: String? = null,
        checkVertex: (GlslStage) -> Unit = {},
    ): ShaderPatchPlan {
        val name = if (complementary) "DoLighting" else "GetLighting"
        val normal = if (complementary) "normalM" else "normal"
        val diffuse = if (complementary) "sceneLighting * vanillaAO + blockLighting"
            else "max(sceneLighting + blockLighting + emissiveLighting, vec3(0.0))"
        val shader = """
            #version ${if (complementary) "330 compatibility" else "120"}
            ${Principled.surface}
            vec3 shadowedSun(vec3 n) { return max(vec3(0.0), n); }
            void $name(inout vec4 color, vec3 viewPos, vec3 $normal) {
                vec3 sceneLighting = shadowedSun($normal);
                vec3 blockLighting = vec3(0.1);
                vec3 emissiveLighting = vec3(0.0);
                float vanillaAO = 1.0;
                vec3 finalDiffuse = $diffuse;
                vec3 light = finalDiffuse;
                $extra
                color.rgb *= light;
            }
            void main() {
                vec4 color = vec4(1.0);
                vec3 $normal = vec3(0.0, 0.0, 1.0), newNormal = $normal;
                vec3 viewPos = vec3(0.0, 0.0, -1.0);
                HeSurface he_Surface;
                $name(color, viewPos, $normal);
                gl_FragData[0] = color;
            }
        """.trimIndent()
        val material = shaderPatch("test:material") {
            program("model", ShaderStage.FRAGMENT) {
                val light = function("main").call(name)
                if (complementary) finishComplementary(light, unlit)
                else light.after("color.rgb += ${modelRadiance(light, "newNormal", unlit)};")
            }
        }
        val host = if (local) litHost(shader, vertex, checkVertex) else shader
        return ShaderPatchPlanner(listOf(material)).plan(ShaderBackend.IRIS, ShaderSources(mapOf(key to host)))
    }

    private fun litHost(shader: String, vertex: String?, checkVertex: (GlslStage) -> Unit): String {
        val sources = listOf("gbuffers_terrain", "gbuffers_block", "gbuffers_entities")
            .associateTo(linkedMapOf()) { StageKey(it, ShaderStage.FRAGMENT) to shader }
        val vertexKey = StageKey("gbuffers_entities", ShaderStage.VERTEX)
        if (vertex != null) sources[vertexKey] = vertex
        val planner = ShaderPatchPlanner(listOf(bslLighting, complementaryLighting, localLighting))
        val plan = planner.plan(ShaderBackend.IRIS, ShaderSources(sources))
        assertEquals(sources.keys - vertexKey, plan.changes.keys - vertexKey, plan.rejected.toString())
        if (vertex != null) checkVertex(GlslStage.parse(plan.changes[vertexKey] ?: vertex))
        return plan.changes.getValue(StageKey("gbuffers_entities", ShaderStage.FRAGMENT))
    }

    @Test
    fun localShadowsFollowTheSurfaceAfterDeformationAndBeforeJitter() {
        val deformed = """
            #version 330 compatibility
            uniform mat4 gbufferModelView;
            void deform(inout vec4 p) { p.y += p.x; }
            void main() {
                vec4 position = gl_Vertex;
                deform(position);
                gl_Position = gl_ProjectionMatrix * gbufferModelView * position;
                gl_Position.xy += vec2(0.001) * gl_Position.w;
            }
        """.trimIndent()
        val fixed = "#version 120\nvoid main() { gl_Position = ftransform(); }"
        for (vertex in listOf(deformed, fixed)) {
            val plan = patch(complementary = vertex == deformed, vertex = vertex) { stage ->
                assertTrue(stage.hasDeclaration("vec3", RECEIVER_POSITION))
                val value = stage.function("main").assignmentValues(RECEIVER_POSITION).single()
                if (vertex == fixed) {
                    assertEquals(1, value.products("gl_ModelViewMatrix", "gl_Vertex").size)
                } else {
                    assertEquals(1, value.products("gbufferModelView", "position").size)
                    val source = stage.print()
                    val shift = source.indexOf("deform(position)")
                    val projection = source.indexOf("gl_Position")
                    assertTrue(shift >= 0 && source.lastIndexOf(RECEIVER_POSITION) in shift until projection)
                }
            }
            val stage = GlslStage.parse(plan.changes.getValue(key))
            val receiver = stage.function("main").call("he_LocalBrdf", 4).arguments[3]
            assertEquals(RECEIVER_POSITION, receiver.referenceName)
            assertTrue(stage.hasDeclaration("vec3", RECEIVER_POSITION))
        }
    }

    @Test
    fun customProjectionKeepsThePackViewRay() {
        val vertex = "#version 120\nvoid main() { gl_Position = ftransform() + vec4(0.1); }"
        val plan = patch(false, vertex = vertex) { assertTrue(it.function("main").references(RECEIVER_POSITION).isEmpty()) }
        val stage = GlslStage.parse(plan.changes.getValue(key))
        val receiver = stage.function("main").call("he_LocalBrdf", 4).arguments[3]
        assertEquals("viewPos", receiver.call("he_PackViewPosition", 1).arguments.single().referenceName)
    }

    @Test
    fun localLightsUseTheMappedNormalAndViewDirectionExactlyOnce() {
        for (complementary in listOf(false, true)) {
            val result = patch(complementary)
            assertTrue(result.rejected.isEmpty(), result.rejected.toString())
            val stage = GlslStage.parse(result.changes.getValue(key))
            val main = stage.function("main")
            val lighting = stage.function(if (complementary) "DoLighting" else "GetLighting")
            assertTrue(stage.calls("he_LocalLighting").isEmpty())
            assertEquals(1, lighting.calls("shadowedSun").size)
            val args = main.call("he_LocalBrdf", 4).arguments
            assertEquals("he_Surface", args[0].referenceName)
            assertEquals(if (complementary) "normalM" else "newNormal", args[1].referenceName)
            assertEquals("-viewPos", args[2].source)
            assertEquals("viewPos", args[3].call("he_PackViewPosition", 1).arguments.single().referenceName)
            assertEquals(1, stage.function("he_LocalBrdf").calls("he_LightRadiance").size)
            val radiance = stage.function("he_LightRadiance")
            assertEquals(1, radiance.calls("he_ProjectedLight").size)
            assertEquals(1, radiance.calls("he_ShadowVisibility").size)
            assertTrue(stage.hasDeclaration("sampler2DArray", "he_ProjectionAtlas"))
            val texture = stage.function("he_ProjectionSample").call("textureLod", 3)
            assertEquals("he_ProjectionAtlas", texture.arguments.first().referenceName)
            assertEquals(1, stage.function("he_LocalBrdf").calls("he_Brdf").size)
            assertEquals(if (complementary) 1 else 0, main.calls("sqrt").size)
        }
    }

    @Test
    fun noBrdfWhenLightingIsDisabledOrMaterialIsUnlit() {
        for (result in listOf(patch(true, unlit = true), patch(false, local = false))) {
            assertTrue(result.rejected.isEmpty(), result.rejected.toString())
            val stage = GlslStage.parse(result.changes.getValue(key))
            assertTrue(stage.functions("he_LocalBrdf").isEmpty())
            assertTrue(stage.function("main").calls("he_Decals").isEmpty())
            assertEquals(1, stage.function("main").references("he_Surface").size)
        }
    }

    @Test
    fun ambiguousDiffuseSitesRejectTheWholeModelPatch() {
        val result = patch(true, extra = "light += he_LocalLighting(viewPos, normal);")
        assertTrue("test:material" in result.rejected)
        assertTrue(result.changes.isEmpty())
    }
}
