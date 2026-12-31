package ru.hollowhorizon.hollowengine.client.shadergraph

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.COMBINE_BUNDLE
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.FUNCTION_INPUT
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.FUNCTION_OUTPUT
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.JOIN_BUNDLE
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.SEPARATE_BUNDLE

class ShaderBundleTest {
    private val alpha = ShaderSocket("Alpha", ShaderType.FLOAT)
    private val roughness = ShaderSocket("Roughness", ShaderType.FLOAT)
    private val surface = ShaderSocket("Surface", ShaderType.BUNDLE)
    private val wet = "test:materials/wet.shaderfunc"

    private val wetness = ShaderGraph(
        target = ShaderTarget.FUNCTION,
        nodes = listOf(
            ShaderGraphNode("in", FUNCTION_INPUT, fields = listOf(surface)),
            ShaderGraphNode("get", SEPARATE_BUNDLE, fields = listOf(roughness)),
            ShaderGraphNode("mul", "hollowengine:math/multiply", values = mapOf("B" to listOf(0.25f))),
            ShaderGraphNode("override", COMBINE_BUNDLE, fields = listOf(roughness)),
            ShaderGraphNode("join", JOIN_BUNDLE),
            ShaderGraphNode("out", FUNCTION_OUTPUT, fields = listOf(surface)),
        ),
        links = listOf(
            ShaderGraphLink("in", "Surface", "get", "Bundle"),
            ShaderGraphLink("get", "Roughness", "mul", "A"),
            ShaderGraphLink("mul", "Out", "override", "Roughness"),
            ShaderGraphLink("override", "Bundle", "join", "A"),
            ShaderGraphLink("in", "Surface", "join", "B"),
            ShaderGraphLink("join", "Bundle", "out", "Surface"),
        ),
    )

    private fun jacket(fields: List<ShaderSocket>) = ShaderGraph(
        nodes = listOf(
            ShaderGraphNode("source", COMBINE_BUNDLE, fields = fields, values = mapOf(
                "Alpha" to listOf(0.75f), "Roughness" to listOf(0.8f),
            )),
            ShaderNodeLibrary.call(wet, wetness),
            ShaderGraphNode("get", SEPARATE_BUNDLE, fields = listOf(alpha, roughness)),
            ShaderGraphNode("out", ShaderNodeLibrary.SURFACE_OUTPUT),
        ),
        links = listOf(
            ShaderGraphLink("source", "Bundle", "call", "Surface"),
            ShaderGraphLink("call", "Surface", "get", "Bundle"),
            ShaderGraphLink("get", "Roughness", "out", "Color"),
            ShaderGraphLink("get", "Alpha", "out", "Alpha"),
        ),
    )

    @Test
    fun firstBundleOverridesOneFieldAndPreservesUnknownFieldsAcrossFiles() {
        val fields = listOf(roughness, alpha, ShaderSocket("SeamMask", ShaderType.VEC2))
        val graph = jacket(fields)
        val fn = ShaderGraphFormat.read(ShaderGraphFormat.write(wetness), wet)
        val compiled = ShaderGraphCompiler.compile(graph) { fn }
        assertTrue(compiled.diagnostics.isEmpty(), compiled.diagnostics.toString())
        assertEquals(fields, compiled.types.bundle("call", "Surface"))
        assertEquals("0.75", compiled.outputs["Alpha"])
        assertTrue("0.8 * 0.25" in compiled.fragment.text, compiled.fragment.text)
        val shadow = ShaderGraphCompiler.compile(graph, requested = setOf("Alpha")) { fn }
        assertEquals(mapOf("Alpha" to "0.75"), shadow.outputs)
        assertTrue(shadow.fragment.statements.isEmpty())
    }

    @Test
    fun missingFieldsAndTypeChangesPointBackToTheCallSite() {
        val missing = ShaderGraphCompiler.compile(jacket(listOf(alpha))) { wetness }
        assertTrue(missing.diagnostics.any { it.problem == ShaderProblem.MISSING_FIELD && it.node == "call" && wet in it.detail })
        val changed = ShaderGraphCompiler.compile(jacket(listOf(alpha, roughness.copy(type = ShaderType.TEXTURE)))) { wetness }
        assertTrue(changed.diagnostics.any { it.problem == ShaderProblem.TYPE_MISMATCH && it.node == "call" })
    }

    @Test
    fun aFunctionCannotRecursivelyExpandItself() {
        val graph = jacket(listOf(roughness, alpha))
        val recursive = wetness.withNode(ShaderNodeLibrary.call(wet, wetness))
        val result = ShaderGraphCompiler.compile(graph) { recursive }
        assertTrue(result.diagnostics.any { it.problem == ShaderProblem.FUNCTION_CYCLE })
        assertTrue(ShaderGraphCompiler.compile(graph) { null }.diagnostics.any { it.problem == ShaderProblem.MISSING_FUNCTION })
    }

    @Test
    fun unusedMaterialInputsAndSamplersAreAbsentFromCoverage() {
        val graph = ShaderNodeLibrary.defaultPbr()
        val compiled = ShaderGraphCompiler.compile(graph, requested = setOf(SurfaceOutputs.ALPHA, SurfaceOutputs.ALPHA_CLIP))
        assertEquals(emptyList(), compiled.diagnostics)
        assertEquals(setOf(ShaderInput.BASE_ALPHA, ShaderInput.BASE_CUTOFF), compiled.inputs)
        assertFalse(ShaderInput.BASE_ROUGHNESS in compiled.inputs)
        assertEquals(ShaderNodeLibrary.PRINCIPLED, compiled.shading)
    }

    @Test
    fun nestedBundlesCarryTexturesWithoutEmittingLocalSamplerVariables() {
        val sampler = ShaderSocket("Fabric", ShaderType.TEXTURE)
        val graph = ShaderGraph(
            properties = listOf(ShaderGraphProperty("Cloth", ShaderType.TEXTURE), ShaderGraphProperty("Unused", ShaderType.TEXTURE)),
            nodes = listOf(
                ShaderGraphNode("tex", ShaderNodeLibrary.PROPERTY, options = mapOf("property" to "Cloth")),
                ShaderGraphNode("maps", COMBINE_BUNDLE, fields = listOf(sampler)),
                ShaderGraphNode("wrapper", COMBINE_BUNDLE, fields = listOf(surface)),
                ShaderGraphNode("unpack", SEPARATE_BUNDLE, fields = listOf(surface)),
                ShaderGraphNode("separate", SEPARATE_BUNDLE, fields = listOf(sampler)),
                ShaderGraphNode("sample", "hollowengine:texture/sample"),
                ShaderGraphNode("out", ShaderNodeLibrary.SURFACE_OUTPUT),
            ),
            links = listOf(
                ShaderGraphLink("tex", "Out", "maps", "Fabric"),
                ShaderGraphLink("maps", "Bundle", "wrapper", "Surface"),
                ShaderGraphLink("wrapper", "Bundle", "unpack", "Bundle"),
                ShaderGraphLink("unpack", "Surface", "separate", "Bundle"),
                ShaderGraphLink("separate", "Fabric", "sample", "Texture"),
                ShaderGraphLink("sample", "RGB", "out", "Color"),
            ),
        )
        val code = ShaderGraphCompiler.compile(graph)
        assertTrue(code.diagnostics.isEmpty(), code.diagnostics.toString())
        assertEquals(listOf(sampler), code.types.bundle("unpack", "Surface"))
        assertTrue("texture(p_Cloth, sg_texture_uv)" in code.fragment.text)
        assertFalse("sampler2D" in code.fragment.text)
        assertEquals(listOf("Cloth"), code.properties.map { it.name })
    }
}
