package ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr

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
    ): ShaderPatchPlan {
        val name = if (complementary) "DoLighting" else "GetLighting"
        val inputs = if (!local) "" else """
            uniform int he_LightCount;
            vec3 he_LightRadiance(int i, vec3 position, out vec3 direction, out float falloff) {
                falloff = 1.0;
                direction = normalize(-position);
                return vec3(1.0);
            }
            vec3 he_LocalLighting(vec3 viewPos, vec3 normal) { return vec3(dot(viewPos, normal)); }
        """
        val shader = """
            #version ${if (complementary) "330 compatibility" else "120"}
            ${Principled.surface}
            $inputs
            vec3 shadowedSun(vec3 n) { return max(vec3(0.0), n); }
            void $name(inout vec4 color, vec3 viewPos, vec3 normal) {
                vec3 light = shadowedSun(normal);
                ${if (local) "light += he_LocalLighting(viewPos, normal);" else ""}
                $extra
                color.rgb *= light;
            }
            void main() {
                vec4 color = vec4(1.0);
                vec3 normalM = vec3(0.0, 0.0, 1.0), newNormal = normalM;
                vec3 viewPos = vec3(0.0, 0.0, -1.0);
                HeSurface he_Surface;
                $name(color, viewPos, normalM);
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
        return ShaderPatchPlanner(listOf(material)).plan(ShaderBackend.IRIS, ShaderSources(mapOf(key to shader)))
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
            assertEquals("viewPos", args[3].referenceName)
            assertEquals(1, stage.function("he_LocalBrdf").calls("he_LightRadiance").size)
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
