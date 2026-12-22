package ru.hollowhorizon.hollowengine.client.models.bedrock

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.manager.ModelSide
import ru.hollowhorizon.hollowengine.client.models.bedrock.BedrockModelLoader.toMeshData
import ru.hollowhorizon.hollowengine.common.utils.json.JsonFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BedrockGeometryTest {
    @Test
    fun `parallel imports preserve root paths and bone indices`() = runBlocking {
        val file = ResourceLocation.parse("test:models/numbering.geo.json")
        val imports = List(24) {
            async(Dispatchers.Default) {
                BedrockModelLoader.load(file, ModelSide.SERVER).nodes.associate { it.name to it.index }
            }
        }.awaitAll()
        for (indices in imports) {
            assertEquals(0, indices[null])
            assertEquals(1, indices["B"])
            assertEquals(2, indices["A"])
            assertEquals(3, indices["C"])
        }
    }

    @Test
    fun `a box with a bone pivot produces a complete mesh in engine coordinates`() {
        val file = JsonFormat.decodeFromString<BedrockFile>(
            """
            {
              "format_version": "1.12.0",
              "minecraft:geometry": [{
                "description": {
                  "identifier": "geometry.box", "texture_width": 32, "texture_height": 32,
                  "visible_bounds_width": 1, "visible_bounds_height": 1, "visible_bounds_offset": [0,0,0]
                },
                "bones": [{
                  "name": "box", "pivot": [1,0,0],
                  "cubes": [{"origin": [2,0,0], "size": [2,3,4], "uv": [0,0]}]
                }]
              }]
            }
            """.trimIndent(),
        )
        val geometry = file.geometries.single()
        val bone = geometry.bones.single()
        val mesh = with(geometry.description) { bone.cubes.single().toMeshData(bone.pivot, textureWidth, textureHeight) }
        assertEquals(setOf(-3f, -1f), mesh.vertices.map { it.x }.toSet())
        assertEquals(36, mesh.indices.size)
        assertTrue(mesh.indices.all { it in mesh.vertices.indices })
        assertEquals(mesh.vertices.size, mesh.uvs.size)
        assertTrue(mesh.uvs.all { it.x in 0f..1f && it.y in 0f..1f })
    }
}
