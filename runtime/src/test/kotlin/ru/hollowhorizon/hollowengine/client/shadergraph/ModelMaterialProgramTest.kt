package ru.hollowhorizon.hollowengine.client.shadergraph

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import ru.hollowhorizon.hollowengine.client.render.lighting.patches.vanillaLighting
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.v2.resolve
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.*
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import ru.hollowhorizon.hollowengine.common.models.DEFAULT_MODEL_MATERIAL

class ModelMaterialProgramTest {
    private fun resource(path: String) = checkNotNull(javaClass.getResourceAsStream("/assets/hollowengine/$path"))
        .bufferedReader().use { it.readText() }

    @Test
    fun replacingGraphPreservesImportedMaterialChannelsAndOverridesOnlyTheSelectedField() {
        val surface = MaterialSpec(
            arguments = mapOf("Metallic" to 0.35f, "Roughness" to 0.4f),
            colors = mapOf("Emission" to Color(0.5f, 0.4f, 0.2f)),
            textures = mapOf("OcclusionMap" to "test:ao.png", "MetallicRoughnessMap" to "test:mr.png"),
        )
        val resolved = MaterialSpec(arguments = mapOf("Roughness" to 0.1f)).resolve(PbrMaterial(surface = surface))
        assertEquals(surface.textures, resolved.surface.textures)
        assertEquals(surface.colors, resolved.surface.colors)
        assertEquals(0.35f, resolved.surface.arguments["Metallic"])
        assertEquals(0.1f, resolved.surface.arguments["Roughness"])
    }

    @Test
    fun movingNodesAndChangingLabelsDoesNotRecompileTheGraph() {
        val graph = ShaderNodeLibrary.defaultPbr()
        val moved = graph.withNodeAt("pbr", 135f, 78f).withCollapsed("base", true)
        assertTrue(graph.sameProgram(moved))
        assertFalse(graph.sameProgram(moved.withValue("pbr", "Metallic", listOf(0.6f))))
    }

    @Test
    fun builtInFunctionsComposeWithoutBakingInTheCallersBundle() {
        val functions = listOf("wetness", "surface_layer").associate { name ->
            val file = "materials/$name.shaderfunc"
            "hollowengine:$file" to ShaderGraphFormat.read(resource(file), file)
        }
        val graph = ShaderNodeLibrary.defaultPbr()
        val path = "hollowengine:materials/surface_layer.shaderfunc"
        val layer = ShaderNodeLibrary.call(path, functions.getValue(path)).copy(id = "layer")
        val wet = "hollowengine:materials/wetness.shaderfunc"
        val call = ShaderNodeLibrary.call(wet, functions.getValue(wet)).copy(id = "wet")
        val assembled = graph.withNode(layer).withNode(call)
            .withLink("base", "Surface", "layer", "Base")
            .withLink("base", "Surface", "layer", "Layer")
            .withLink("layer", "Surface", "wet", "Surface")
            .withLink("wet", "Surface", "pbr", "Surface")
        val code = ShaderGraphCompiler.compile(assembled, lookup = functions::get)
        assertTrue(code.diagnostics.isEmpty(), code.diagnostics.toString())
        assertTrue("mix(" in code.fragment.text)
        assertTrue("normalize(" in code.fragment.text)
        val alpha = ShaderGraphCompiler.compile(assembled, requested = setOf(SurfaceOutputs.ALPHA), lookup = functions::get)
        assertTrue(alpha.diagnostics.isEmpty(), alpha.diagnostics.toString())
        assertEquals(setOf(ShaderInput.BASE_ALPHA), alpha.inputs)
        assertTrue(alpha.fragment.statements.isEmpty())
    }

    @Test
    fun labPbrReadsOnlyTheMapForTheRequestedChannel() {
        val graph = ShaderNodeLibrary.defaultPbr()
            .withNode(ShaderGraphNode("decode", "hollowengine:texture/lab_pbr"))
            .withNode(ShaderGraphNode("sample", "hollowengine:texture/sample"))
            .withLink("sample", "RGBA", "decode", "Normal Map")
            .withLink("decode", "Normal", "pbr", "Normal")
            .withLink("decode", "Roughness", "pbr", "Roughness")
        val roughness = ShaderGraphCompiler.compile(graph, requested = setOf("Roughness"))
        assertTrue(roughness.diagnostics.isEmpty(), roughness.diagnostics.toString())
        assertFalse(ShaderInput.MAIN_TEXTURE in roughness.inputs)
        val normal = ShaderGraphCompiler.compile(graph, requested = setOf("Normal"))
        assertTrue(normal.diagnostics.isEmpty(), normal.diagnostics.toString())
        assertTrue(ShaderInput.MAIN_TEXTURE in normal.inputs)
        assertTrue("vec2(1.0, -1.0)" in normal.fragment.text)
    }

    @Test
    fun modelVariantsExtendTheLitHostAndKeepInstanceTransforms() {
        val base = GLTF_ENTITY.substringAfter(':')
        fun stage(ext: String) = resource("shaders/core/$base.$ext").lineSequence()
            .filterNot { it.startsWith("#moj_import") }.joinToString("\n")
        val vertex = StageKey(GLTF_ENTITY, ShaderStage.VERTEX)
        val fragment = StageKey(GLTF_ENTITY, ShaderStage.FRAGMENT)
        val raw = ShaderSources(mapOf(vertex to stage("vsh"), fragment to stage("fsh")))
        val parent = ShaderPatchPlanner(listOf(vanillaLighting)).plan(ShaderBackend.VANILLA, raw)
        assertTrue(parent.rejected.isEmpty(), parent.rejected.toString())
        val host = MaterialPipeline(ShaderBackend.VANILLA, raw.overlay(parent.changes),
            mapOf(GLTF_ENTITY to GLTF_ENTITY), mapOf(GLTF_ENTITY to parent))
        val graph = ShaderGraphFormat.read(resource("materials/pbr.material"), DEFAULT_MODEL_MATERIAL)
        val plan = checkNotNull(host.plan(DEFAULT_MODEL_MATERIAL, graph))
        assertTrue(plan.rejected.isEmpty(), plan.rejected.toString())
        assertEquals(2, plan.groups.size)
        val instanced = plan.groups.last().values.single().plan
        val vs = GlslStage.parse(instanced.changes.getValue(vertex))
        val fs = GlslStage.parse(instanced.changes.getValue(fragment))
        assertTrue(vs.function("main").calls(INSTANCE_MODEL_VIEW).isNotEmpty())
        assertTrue(fs.function("main").calls("he_Principled").isNotEmpty())
        assertEquals(4, instanced.resources.filterIsInstance<TextureSampler>().size)
        assertEquals(1, instanced.resources.filterIsInstance<BufferSampler>().size)
    }
}
