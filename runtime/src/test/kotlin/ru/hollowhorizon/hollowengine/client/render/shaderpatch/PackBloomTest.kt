package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PackBloomTest {
    private fun supports(input: String, atlas: String, enabled: Boolean): Boolean {
        val sources = ShaderSources(mapOf(
            StageKey("composite4", ShaderStage.FRAGMENT) to """
                #version 150
                uniform sampler2D colortex0, colortex2;
                vec3 BloomTile(float l, vec2 uv, vec2 offset) { return texture($input, uv).rgb; }
                void main() { vec3 v = BloomTile(1.0, vec2(0), vec2(0)); }
            """.trimIndent(),
            StageKey("composite5", ShaderStage.FRAGMENT) to """
                #version 150
                uniform sampler2D colortex0, colortex1, colortex3;
                vec3 GetBloomTile(float l, vec2 uv, vec2 offset) { return texture($atlas, uv).rgb; }
                void Bloom(inout vec3 color, vec2 uv) { color += GetBloomTile(1.0, uv, vec2(0)); }
                void main() {
                    vec3 color = texture(colortex0, vec2(0)).rgb;
                    ${if (enabled) "Bloom(color, vec2(0));" else ""}
                }
            """.trimIndent(),
        ))
        return packBloom in ShaderPatchPlanner(listOf(packBloom)).plan(ShaderBackend.IRIS, sources).accepted
    }

    @Test
    fun requiresAnActiveBloomChainSamplingTheSameSceneAndAtlas() {
        assertTrue(supports("colortex0", "colortex1", true))
        assertFalse(supports("colortex2", "colortex1", true))
        assertFalse(supports("colortex0", "colortex3", true))
        assertFalse(supports("colortex0", "colortex1", false))
    }
}
