package ru.hollowhorizon.hollowengine.client.shadergraph

import com.mojang.blaze3d.preprocessor.GlslPreprocessor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import ru.hollowhorizon.hollowengine.client.render.lighting.LocalLightInputs
import ru.hollowhorizon.hollowengine.client.render.lighting.patches.vanillaLighting
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.v2.resolve
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.*
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderInput as PatchInput
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.ShaderPreprocessor
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.blockStatements
import ru.hollowhorizon.hollowengine.common.models.DEFAULT_MODEL_MATERIAL

class ModelMaterialProgramTest {
    private fun resource(path: String) = checkNotNull(javaClass.getResourceAsStream("/assets/hollowengine/$path"))
        .bufferedReader().use { it.readText() }

    @Test
    fun replacingGraphPreservesImportedMaterialChannelsAndOverridesOnlyTheSelectedField() {
        val surface = MaterialSpec(
            arguments = mapOf("Metallic" to 0.35f, "Roughness" to 0.4f),
            colors = mapOf("Emission" to Color(0.5f, 0.4f, 0.2f)),
            textures = mapOf(
                "OcclusionMap" to TextureSource.Asset("test:ao.png"),
                "MetallicRoughnessMap" to TextureSource.Asset("test:mr.png"),
            ),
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

    private fun hostSources(): ShaderSources {
        val base = GLTF_ENTITY.substringAfter(':')
        val imports = object : GlslPreprocessor() {
            override fun applyImport(relative: Boolean, path: String): String {
                if (relative) return resource("shaders/core/$path")
                return checkNotNull(javaClass.getResourceAsStream("/assets/minecraft/shaders/include/$path"))
                    .bufferedReader().use { it.readText() }
            }
        }
        fun stage(ext: String) = ShaderPreprocessor.expand(imports.process(resource("shaders/core/$base.$ext")).joinToString(""))
        val vertex = StageKey(GLTF_ENTITY, ShaderStage.VERTEX)
        val fragment = StageKey(GLTF_ENTITY, ShaderStage.FRAGMENT)
        return ShaderSources(mapOf(vertex to stage("vsh"), fragment to stage("fsh")))
    }

    @Test
    fun `projection and material helpers precede their callers after Minecraft expands shader imports`() {
        val raw = hostSources()
        val parent = ShaderPatchPlanner(listOf(vanillaLighting)).plan(ShaderBackend.VANILLA, raw)
        val host = checkNotNull(ShaderPatches.pipeline(
            ShaderBackend.VANILLA, raw.overlay(parent.changes), parents = mapOf(GLTF_ENTITY to parent)
        ).materials)
        val graph = ShaderNodeLibrary.defaultPbr()
            .withNode(ShaderGraphNode("volume", ShaderNodeLibrary.PRINCIPLED_VOLUME))
            .withNode(ShaderGraphNode("wave", ShaderNodeLibrary.EXPRESSION, options = mapOf(
                "expression" to "0.1 * sin(time * 2)", "type" to "float",
            )))
            .withNode(ShaderGraphNode("move", "hollowengine:normal/offset"))
            .withLink("wave", "Out", "move", "Amount")
            .withLink("move", "Offset", "output", SurfaceOutputs.VERTEX_OFFSET)
            .withLink("volume", "Volume", "output", "Volume")
        val path = "test:materials/pulse.material"
        val plan = checkNotNull(host.plan(path, graph))
        assertTrue(plan.rejected.isEmpty(), plan.rejected.toString())
        val variants = plan.groups.flatMap { it.values }.associateBy { it.name }
        for (instanced in listOf(false, true)) for (pass in listOf(ModelPass.OPAQUE, ModelPass.SHADOW)) {
            val variant = variants.getValue(pass.variant(path, instanced))
            for (stage in listOf(ShaderStage.VERTEX, ShaderStage.FRAGMENT)) {
                val source = variant.plan.changes.getValue(StageKey(GLTF_ENTITY, stage))
                val projection = source.indexOf("uniform mat4 ProjMat")
                val direction = source.indexOf("vec3 he_ViewDirection")
                val evaluator = source.indexOf(if (stage == ShaderStage.VERTEX) "vec3 he_MaterialOffset" else "HeSurface he_EvaluateMaterial")
                val main = source.indexOf("void main")
                assertTrue(projection in 0 until direction && direction < evaluator && evaluator < main, "${variant.name} $stage")
                if (stage == ShaderStage.VERTEX) {
                    assertTrue(source.indexOf("vec4 minecraft_mix_light") in 0 until projection)
                    assertTrue(source.indexOf("uniform float sg_time") in 0 until evaluator)
                }
            }
        }
    }

    @Test
    fun `normal offsets and alpha coverage use the same camera transform as the vertex`() {
        val raw = hostSources()
        val parent = ShaderPatchPlanner(listOf(vanillaLighting)).plan(ShaderBackend.VANILLA, raw)
        val host = checkNotNull(ShaderPatches.pipeline(
            ShaderBackend.VANILLA, raw.overlay(parent.changes), parents = mapOf(GLTF_ENTITY to parent)
        ).materials)
        for (surface in listOf(ShaderNodeLibrary.defaultPbr(), ShaderNodeLibrary.defaultSurface())) {
            val shader = checkNotNull(surface.shadingNode).id
            val graph = surface
                .withNode(ShaderGraphNode("move", "hollowengine:normal/offset"))
                .withNode(ShaderGraphNode("mask", "hollowengine:normal/lambert"))
                .withLink("move", "Offset", "output", SurfaceOutputs.VERTEX_OFFSET)
                .withLink("mask", "Light", shader, SurfaceOutputs.ALPHA)
            val path = "test:materials/$shader.material"
            val plan = checkNotNull(host.plan(path, graph))
            assertTrue(plan.rejected.isEmpty(), plan.rejected.toString())
            val variants = plan.groups.flatMap { it.values }.associateBy { it.name }
            for (instanced in listOf(false, true)) for (pass in listOf(ModelPass.OPAQUE, ModelPass.SHADOW)) {
                val changes = variants.getValue(pass.variant(path, instanced)).plan.changes
                val vertex = GlslStage.parse(changes.getValue(StageKey(GLTF_ENTITY, ShaderStage.VERTEX)))
                val main = vertex.function("main")
                val matrix = if (instanced) "he_ObjectToView" else "ModelViewMat"
                assertTrue(main.localInitializers("viewPosition").single().references(matrix).isNotEmpty())
                val normal = main.call("he_MaterialViewNormal", 2)
                assertEquals(listOf(matrix, "Normal"), normal.arguments.map { it.referenceName })
                val transform = vertex.function("he_MaterialViewNormal")
                assertTrue(transform.call("transpose", 1).arguments.single().isCall("inverse", 1))
                val offset = main.call("he_MaterialOffset", 6)
                val prior = offset.blockStatements.takeWhile { !it.contains(offset) }
                assertTrue(prior.any { it.contains(normal) })
                assertEquals("he_MaterialNormal", offset.arguments[3].referenceName)
                val fragment = GlslStage.parse(changes.getValue(StageKey(GLTF_ENTITY, ShaderStage.FRAGMENT)))
                val evaluate = fragment.function("main").call("he_EvaluateMaterial", 7)
                assertEquals(1, evaluate.arguments[4].references("he_MaterialNormal").size)
            }
        }
    }

    @Test
    fun replacingLightingPreservesUnrelatedHostBindings() {
        val raw = hostSources()
        val addon = shaderPatch("test:vertex_offset") {
            val offset = uniform<Float>("Offset")
            program(GLTF_ENTITY, ShaderStage.VERTEX) {
                declare(offset)
                function("main").append("gl_Position.x += Offset;")
            }
        }
        val parent = ShaderPatchPlanner(listOf(vanillaLighting, addon)).plan(ShaderBackend.VANILLA, raw)
        assertTrue(parent.rejected.isEmpty(), parent.rejected.toString())
        val host = checkNotNull(ShaderPatches.pipeline(
            ShaderBackend.VANILLA, raw.overlay(parent.changes), parents = mapOf(GLTF_ENTITY to parent)
        ).materials)
        val unlit = checkNotNull(host.plan("test:unlit.material", ShaderNodeLibrary.defaultSurface()))
        assertEquals(2, unlit.groups.size)
        for (variant in unlit.groups.flatMap { it.values }) {
            val plan = variant.plan
            assertTrue(addon.id in plan.applied && vanillaLighting.id !in plan.applied)
            val inputs = plan.resourcesByProgram.getValue(GLTF_ENTITY).filterIsInstance<PatchInput>()
            assertTrue(inputs.any { it.name == "Offset" })
            assertFalse(inputs.any { it in LocalLightInputs.inputs })
        }
        assertTrue(vanillaLighting.id in parent.applied)
    }

    @Test
    fun localShadowCoverageIncludesAnimatedOffsetsAndExcludesLighting() {
        val raw = hostSources()
        val parent = ShaderPatchPlanner(listOf(vanillaLighting)).plan(ShaderBackend.VANILLA, raw)
        val host = checkNotNull(ShaderPatches.pipeline(
            ShaderBackend.VANILLA, raw.overlay(parent.changes), parents = mapOf(GLTF_ENTITY to parent)
        ).materials)
        val graph = ShaderNodeLibrary.defaultPbr()
            .withNode(ShaderGraphNode("time", "hollowengine:input/time"))
            .withNode(ShaderGraphNode("wave", "hollowengine:math/sine"))
            .withLink("time", "Time", "wave", "In")
            .withLink("wave", "Out", "output", SurfaceOutputs.VERTEX_OFFSET)
        val plan = checkNotNull(host.plan(DEFAULT_MODEL_MATERIAL, graph))
        assertTrue(plan.rejected.isEmpty(), plan.rejected.toString())
        val variants = plan.groups.flatMap { it.values }.associateBy { it.name }
        for (instanced in listOf(false, true)) {
            val depth = variants.getValue(ModelPass.SHADOW.variant(DEFAULT_MODEL_MATERIAL, instanced)).plan
            val vertex = GlslStage.parse(depth.changes.getValue(StageKey(GLTF_ENTITY, ShaderStage.VERTEX)))
            assertTrue(vertex.function("main").calls("he_MaterialOffset").isNotEmpty())
            assertTrue(vertex.function("he_MaterialOffset").calls("sin").isNotEmpty())
            assertTrue(depth.resources.filterIsInstance<PatchInput>().any { it.name == ShaderInput.TIME.glsl })
            assertTrue(vanillaLighting.id !in depth.applied)
            assertTrue(vanillaLighting.id in variants.getValue(ModelPass.OPAQUE.variant(DEFAULT_MODEL_MATERIAL, instanced)).plan.applied)
        }
    }

    @Test
    fun modelVariantsExtendTheLitHostAndKeepInstanceTransforms() {
        val raw = hostSources()
        val vertex = StageKey(GLTF_ENTITY, ShaderStage.VERTEX)
        val fragment = StageKey(GLTF_ENTITY, ShaderStage.FRAGMENT)
        val parent = ShaderPatchPlanner(listOf(vanillaLighting)).plan(ShaderBackend.VANILLA, raw)
        assertTrue(parent.rejected.isEmpty(), parent.rejected.toString())
        val host = checkNotNull(ShaderPatches.pipeline(
            ShaderBackend.VANILLA, raw.overlay(parent.changes), parents = mapOf(GLTF_ENTITY to parent)
        ).materials)
        val graph = ShaderGraphFormat.read(resource("materials/pbr.material"), DEFAULT_MODEL_MATERIAL)
        val plan = checkNotNull(host.plan(DEFAULT_MODEL_MATERIAL, graph))
        assertTrue(plan.rejected.isEmpty(), plan.rejected.toString())
        assertEquals(2, plan.groups.size)
        val variants = plan.groups.last()
        val depth = variants.getValue(ModelPass.SHADOW.variant(DEFAULT_MODEL_MATERIAL, true)).plan
        assertTrue(GlslStage.parse(depth.changes.getValue(vertex)).function("main").calls(INSTANCE_MODEL_VIEW).isNotEmpty())
        val coverage = GlslStage.parse(depth.changes.getValue(fragment)).function("main")
        assertTrue(coverage.calls("he_EvaluateMaterial").isNotEmpty())
        assertTrue(coverage.calls("he_Principled").isEmpty())
        assertFalse(depth.resources.any { it in LocalLightInputs.inputs })
        val instanced = variants.getValue(ModelPass.OPAQUE.variant(DEFAULT_MODEL_MATERIAL, true)).plan
        val vs = GlslStage.parse(instanced.changes.getValue(vertex))
        val fs = GlslStage.parse(instanced.changes.getValue(fragment))
        assertTrue(vs.function("main").calls(INSTANCE_MODEL_VIEW).isNotEmpty())
        assertTrue(fs.function("main").calls("he_Principled").isNotEmpty())
        assertEquals(setOf("sg_normalMap", "sg_mrMap", "sg_aoMap", "sg_emissionMap", "he_Sun", "he_Moon", "he_Panorama",
            "he_SceneColor", "he_SceneDepth"),
            instanced.resources.filterIsInstance<TextureSampler>().map { it.name }.toSet())
        assertTrue(vs.function("main").references("UV2").isEmpty())
        assertTrue(vs.function("main").references("InstanceUV2").isNotEmpty())
        assertTrue(fs.function("he_Principled").calls("he_Environment").isNotEmpty())
        val buffers = instanced.resources.filterIsInstance<BufferSampler>()
        assertEquals(
            mapOf(TRANSFORMS_UNIFORM to "samplerBuffer", "he_Lights" to "samplerBuffer", "he_Clusters" to "usamplerBuffer"),
            buffers.associate { it.name to it.type },
        )
        val radiance = fs.function("he_LocalBrdf").call("he_LightRadiance", 6)
        assertEquals(1, fs.function("he_LightRadiance").calls("he_ShadowVisibility").size)
        assertEquals("he_LightIndex", radiance.arguments.first().call("he_LightIndex", 2).name)
    }
}
