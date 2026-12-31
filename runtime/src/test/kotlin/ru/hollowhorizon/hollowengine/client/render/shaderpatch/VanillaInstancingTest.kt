package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VanillaInstancingTest {
    private val stage = StageKey(GLTF_ENTITY, ShaderStage.VERTEX)
    private val vertex = """
        #version 150
        in vec3 Position;
        in vec3 Normal;
        in ivec2 UV1;
        in ivec2 UV2;
        uniform mat4 ModelViewMat;
        uniform mat3 NormalMat;
        void main() {
            gl_Position = ModelViewMat * vec4(Position, 1.0);
            shade(NormalMat * Normal, UV1, UV2);
        }
    """.trimIndent()

    @Test
    fun onlyTheDedicatedVariantReadsTheInstanceBuffer() {
        val ordinary = StageKey("minecraft:rendertype_entity_cutout", ShaderStage.VERTEX)
        val inputs = ShaderSources(mapOf(stage to vertex, ordinary to vertex))
        val pipeline = ShaderPatches.pipeline(ShaderBackend.VANILLA, inputs)
        assertTrue(pipeline.rejected.isEmpty(), pipeline.rejected.toString())
        val variant = pipeline.groups.single().getValue(INSTANCED_OPAQUE)
        assertEquals(GLTF_ENTITY, variant.source)
        val plan = variant.plan
        assertEquals(setOf(stage), plan.changes.keys, plan.rejected.toString())
        val patched = GlslStage.parse(plan.changes.getValue(stage))
        val main = patched.function("main")
        assertTrue(main.references("ModelViewMat").isEmpty())
        assertTrue(main.references("NormalMat").isEmpty())
        assertEquals(1, main.calls(INSTANCE_MODEL_VIEW).size)
        assertEquals(1, main.references("he_ObjectToView").size)
        val arguments = main.call("shade").arguments
        assertEquals(1, arguments[0].calls("_he_NormalMat").size)
        assertEquals("InstanceUV1", arguments[1].referenceName)
        assertEquals("InstanceUV2", arguments[2].referenceName)
        assertEquals(1, patched.function("_he_SlotMat").references("_he_Slot").size)
        assertTrue(patched.references("gl_ProjectionMatrix").isEmpty())
        assertEquals(vertex, inputs[stage])
        assertEquals(vertex, inputs[ordinary])
    }

    @Test
    fun hiddenSlotsExitBeforeAnyViewSpaceDisplacement() {
        val moved = vertex.replace("shade(", "gl_Position += displacement(Position); shade(")
        val inputs = ShaderSources(mapOf(stage to moved))
        val pipeline = ShaderPatches.pipeline(ShaderBackend.VANILLA, inputs)
        val shader = pipeline.groups.single().getValue(INSTANCED_OPAQUE).plan.changes.getValue(stage)
        val body = shader.substringAfter("void main")
        assertTrue(body.indexOf("_he_SlotMat") in 0 until body.indexOf("return"))
        assertTrue(body.indexOf("return") in 0 until body.indexOf("displacement"))
    }

    @Test
    fun incompatibleVertexDoesNotPublishAPartialInstancingProgram() {
        val incomplete = vertex.substringBefore("shade(") + "}"
        val inputs = ShaderSources(mapOf(stage to incomplete))
        val pipeline = ShaderPatches.pipeline(ShaderBackend.VANILLA, inputs)
        assertTrue(INSTANCED_OPAQUE in pipeline.rejected, pipeline.rejected.toString())
        assertTrue(pipeline.groups.isEmpty())
        assertEquals(incomplete, inputs[stage])
    }

    @Test
    fun samplerArraysResolveIndividualEntriesInsideStructures() {
        assertEquals("maps[3]", samplerElement("maps[0]", 3))
        assertEquals("maps[3]", samplerElement("maps", 3))
        assertEquals("lights[0].layers[2]", samplerElement("lights[0].layers[0]", 2))
        assertEquals("layers[2].albedo", samplerElement("layers[0].albedo", 2))
    }
}
