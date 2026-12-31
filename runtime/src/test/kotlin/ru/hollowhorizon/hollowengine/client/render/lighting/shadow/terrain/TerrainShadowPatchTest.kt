package ru.hollowhorizon.hollowengine.client.render.lighting.shadow.terrain

import ru.hollowhorizon.hollowengine.client.render.shaderpatch.*
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TerrainShadowPatchTest {
    private val stage = StageKey(TERRAIN_SHADOW, ShaderStage.VERTEX)

    private fun patch(host: String) = ShaderPatchPlanner(listOf(terrainShadowPatch)).plan(
        ShaderBackend.IRIS, ShaderSources(mapOf(stage to host.trimIndent())),
    )

    @Test
    fun keepsWavingAndSkipsSolarProjectionAndVoxelWrites() {
        val plan = patch("""
            #version 330 compatibility
            attribute vec4 mc_Entity;
            vec2 lmCoord;
            vec2 GetLightMapCoordinates() { return gl_MultiTexCoord1.xy; }
            void DoWave(inout vec3 position, int mat) { if (mat == 123 || mat == 129) position.x += lmCoord.y; }
            void UpdateVoxelMap(int material) {}
            void main() {
                int mat = int(mc_Entity.x + 0.5);
                vec4 pos = gl_Vertex;
                lmCoord = GetLightMapCoordinates();
                DoWave(pos.xyz, mat);
                UpdateVoxelMap(mat);
                gl_Position = gl_ModelViewProjectionMatrix * pos;
            }
        """)
        val source = GlslStage.parse(plan.changes.getValue(stage))
        assertEquals(setOf(123, 129), source.waveMaterials()?.toSet())
        val main = source.function("main")
        assertEquals(1, main.calls("DoWave").size)
        assertEquals(1, main.calls("GetLightMapCoordinates").size)
        assertTrue(main.calls("UpdateVoxelMap").isEmpty())
        assertTrue(main.references("gl_ModelViewProjectionMatrix").isEmpty())
        assertEquals(1, main.references("he_DepthMatrix").size)
    }

    @Test
    fun requiresTheCompleteTopVertexContract() {
        val host = """
            #version 120
            attribute vec4 mc_midTexCoord;
            attribute vec4 mc_Entity;
            vec3 WavingBlocks(vec3 position, float top) {
                if (mc_Entity.x == 121) position += vec3(top);
                return position;
            }
            void main() {
                gl_Position = vec4(WavingBlocks(gl_Vertex.xyz, 1.0), 1.0);
            }
        """
        val source = GlslStage.parse(patch(host).changes.getValue(stage))
        assertEquals(setOf(121), source.waveMaterials()?.toSet())
        assertNull(GlslStage.parse(patch(host.replace("== 121", "> 121")).changes.getValue(stage)).waveMaterials())
        val main = source.function("main")
        assertEquals(1, main.calls("WavingBlocks").size)
        assertEquals(1, main.references("mc_midTexCoord").size)
        assertTrue(patch(host.replace("attribute vec4 mc_midTexCoord;", "")).changes.isEmpty())
    }
}
