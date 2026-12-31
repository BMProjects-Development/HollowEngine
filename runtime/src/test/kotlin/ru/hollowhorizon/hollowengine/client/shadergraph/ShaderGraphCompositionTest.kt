package ru.hollowhorizon.hollowengine.client.shadergraph

import kotlin.test.*

class ShaderGraphCompositionTest {
    private val childPath = "test:materials/coat.material"
    private val grain = ShaderGraphProperty("Grain", ShaderType.TEXTURE, texture = "test:textures/grain.png")

    private val coat = ShaderGraph(
        properties = listOf(grain),
        nodes = listOf(
            ShaderGraphNode("grain", ShaderNodeLibrary.PROPERTY, options = mapOf("property" to grain.name)),
            ShaderGraphNode("sample", "hollowengine:texture/sample"),
            ShaderGraphNode("bsdf", ShaderNodeLibrary.PRINCIPLED, values = mapOf("Coat" to listOf(0.7f))),
            ShaderGraphNode("out", ShaderNodeLibrary.MATERIAL_OUTPUT),
        ),
        links = listOf(
            ShaderGraphLink("grain", "Out", "sample", "Texture"),
            ShaderGraphLink("sample", "RGB", "bsdf", "BaseColor"),
            ShaderGraphLink("bsdf", "BSDF", "out", "Surface"),
        ),
    )
    private val outer = ShaderGraph(
        properties = listOf(ShaderGraphProperty("NestedTexture0", ShaderType.TEXTURE)),
        nodes = listOf(
            ShaderNodeLibrary.call(childPath, coat),
            ShaderGraphNode("bsdf", ShaderNodeLibrary.PRINCIPLED, values = mapOf("Roughness" to listOf(0.12f))),
            ShaderGraphNode("out", ShaderNodeLibrary.MATERIAL_OUTPUT),
        ),
        links = listOf(
            ShaderGraphLink("call", "Surface", "bsdf", "Surface"),
            ShaderGraphLink("bsdf", "BSDF", "out", "Surface"),
        ),
    )

    @Test
    fun `a nested texture keeps its own binding and implicit shading defaults stay implicit`() {
        val code = ShaderGraphCompiler.compile(outer) { coat }
        assertTrue(code.diagnostics.isEmpty(), code.diagnostics.toString())
        assertEquals(setOf("BaseColor", "Coat", "Roughness"), code.explicitFields)
        val texture = code.properties.single()
        assertEquals(grain.texture, texture.texture)
        assertFalse(outer.properties.any { it.name == texture.name })
        assertTrue(propertyUniform(texture.name) in code.fragment.text)
        assertFalse(ShaderInput.MAIN_TEXTURE in code.inputs)
        val preview = ShaderGraphCompiler.compilePreview(outer) { coat }
        assertEquals(texture.texture, preview.properties.single().texture)
        val shadow = ShaderGraphCompiler.compile(outer, requested = setOf(SurfaceOutputs.ALPHA)) { coat }
        assertTrue(shadow.properties.isEmpty())
    }

    @Test
    fun `a nested material keeps extra fields available to its consumer without binding unread ones`() {
        val mask = ShaderSocket("Seam", ShaderType.FLOAT, listOf(0.7f), label = "Seam mask")
        val layer = coat.withNode(ShaderGraphNode("fields", ShaderNodeLibrary.COMBINE_BUNDLE, fields = listOf(mask)))
            .withLink("fields", "Bundle", "bsdf", "Surface")
        val graph = outer.withNode(ShaderGraphNode("split", ShaderNodeLibrary.SEPARATE_BUNDLE, fields = listOf(mask)))
            .withLink("call", "Surface", "split", "Bundle")
            .withLink("split", "Seam", "bsdf", "Alpha")
        val code = ShaderGraphCompiler.compile(graph, requested = setOf(SurfaceOutputs.ALPHA)) { layer }
        assertTrue(code.diagnostics.isEmpty(), code.diagnostics.toString())
        assertEquals("0.7", code.outputs[SurfaceOutputs.ALPHA])
        assertEquals("Seam mask", code.types.bundle("call", "Surface").single { it.name == "Seam" }.label)
        assertTrue(code.properties.isEmpty())
    }

    @Test
    fun `a custom export named Emission does not activate the glow pass`() {
        val material = ShaderNodeLibrary.defaultSurface()
        val output = material.node("output")!!
        val graph = material.copy(nodes = material.nodes - output + output.copy(
            fields = listOf(ShaderSocket("Emission", ShaderType.FLOAT)), values = mapOf("Emission" to listOf(1f)),
        ))
        val compiled = ShaderGraphCompiler.compile(graph)
        assertFalse(SurfaceOutputs.EMISSION in compiled.linkedOutputs)
        assertTrue(compiled.inheritsCutoff)
        val overridden = ShaderGraphCompiler.compile(graph.withValue("unlit", "AlphaCutoff", listOf(0f)))
        assertFalse(overridden.inheritsCutoff)
        assertEquals("0.0", overridden.outputs[SurfaceOutputs.ALPHA_CLIP])
    }

    @Test
    fun `texture sampling follows each host stage even inside a nested material`() {
        val graph = outer.withNode(ShaderGraphNode("offset", "hollowengine:texture/sample"))
            .withLink("offset", "RGB", "out", SurfaceOutputs.VERTEX_OFFSET)
        val a = ShaderGraphCompiler.compile(graph, glsl = ShaderGlslVersions(120, 330)) { coat }
        val b = ShaderGraphCompiler.compile(graph, glsl = ShaderGlslVersions(330, 120)) { coat }
        assertTrue(a.diagnostics.isEmpty(), a.diagnostics.toString())
        assertTrue(b.diagnostics.isEmpty(), b.diagnostics.toString())
        assertTrue("texture2DLod(Sampler0, sg_texture_uv, 0.0)" in a.vertex.text, a.vertex.text)
        assertTrue("textureLod(Sampler0, sg_texture_uv, 0.0)" in b.vertex.text, b.vertex.text)
        assertTrue("texture(" in a.fragment.text, a.fragment.text)
        assertTrue("texture2D(" in b.fragment.text, b.fragment.text)
    }

    @Test
    fun `connecting a parent sampler replaces the nested texture entirely`() {
        val property = outer.properties.single()
        val graph = outer.withNode(ShaderGraphNode("sample", ShaderNodeLibrary.PROPERTY, options = mapOf("property" to property.name)))
            .withLink("sample", "Out", "call", "Grain")
        val code = ShaderGraphCompiler.compile(graph) { coat }
        assertTrue(code.diagnostics.isEmpty())
        assertEquals(listOf(property), code.properties)
        assertTrue(propertyUniform(property.name) in code.fragment.text)
    }

    @Test
    fun `only the active shading model controls compatibility across reroutes`() {
        val rerouted = coat.withReroute(coat.links.last(), "route", 0f, 0f)
        assertTrue(rerouted.isPrincipled)
        val changed = rerouted.withNode(ShaderGraphNode("unlit", ShaderNodeLibrary.UNLIT))
            .withLink("unlit", "BSDF", "route", ShaderNodeLibrary.REROUTE_INPUT)
        assertFalse(changed.isPrincipled)
        assertEquals(ShaderNodeLibrary.UNLIT, ShaderGraphCompiler.compile(changed).shading)
    }

    @Test
    fun `depth requirements follow only the selected outputs`() {
        val post = ShaderNodeLibrary.defaultPost().withNode(ShaderGraphNode("depth", "hollowengine:input/scene_depth"))
        fun compile(socket: String) = ShaderGraphCompiler.compile(post.withLink("depth", socket, "output", PostOutputs.COLOR))
        val scene = compile("Scene")
        assertTrue(scene.diagnostics.isEmpty(), scene.diagnostics.toString())
        assertTrue(ShaderInput.SCENE_DEPTH in scene.inputs)
        assertFalse(ShaderInput.FRAGMENT_DEPTH in scene.inputs)
        val both = compile("Difference")
        assertTrue(ShaderInput.SCENE_DEPTH in both.inputs && ShaderInput.FRAGMENT_DEPTH in both.inputs)
        assertTrue(both.diagnostics.any { it.problem == ShaderProblem.UNAVAILABLE_INPUT })
    }

    @Test
    fun `a function validates required fields against its selected caller only`() {
        val function = ShaderGraph(
            target = ShaderTarget.FUNCTION,
            nodes = listOf(
                ShaderGraphNode("input", ShaderNodeLibrary.FUNCTION_INPUT, fields = listOf(ShaderSocket("Layer", ShaderType.BUNDLE))),
                ShaderGraphNode("read", ShaderNodeLibrary.SEPARATE_BUNDLE, fields = listOf(ShaderSocket("Mask", ShaderType.FLOAT))),
                ShaderGraphNode("output", ShaderNodeLibrary.FUNCTION_OUTPUT, fields = listOf(ShaderSocket("Weight", ShaderType.FLOAT))),
            ),
            links = listOf(
                ShaderGraphLink("input", "Layer", "read", "Bundle"),
                ShaderGraphLink("read", "Mask", "output", "Weight"),
            ),
        )
        val standalone = ShaderGraphCompiler.compile(function)
        assertTrue(standalone.diagnostics.isEmpty())
        val missing = ShaderGraphCompiler.compile(function, hints = mapOf("Layer" to emptyList()))
        assertTrue(missing.diagnostics.any { it.problem == ShaderProblem.MISSING_FIELD && it.node == "read" })
        val mask = ShaderSocket("Mask", ShaderType.FLOAT, listOf(0.25f))
        val matching = ShaderGraphCompiler.compile(function, hints = mapOf("Layer" to listOf(mask)))
        assertTrue(matching.diagnostics.isEmpty())
        assertEquals("0.25", matching.outputs["Weight"])
    }

    @Test
    fun `a bundle on an expression pin is diagnosed before emitting GLSL`() {
        val graph = ShaderGraph(
            nodes = listOf(
                ShaderGraphNode("source", ShaderNodeLibrary.COMBINE_BUNDLE),
                ShaderGraphNode("expression", ShaderNodeLibrary.EXPRESSION, options = mapOf("expression" to "amount + 1")),
                ShaderGraphNode("out", ShaderNodeLibrary.SURFACE_OUTPUT),
            ),
            links = listOf(
                ShaderGraphLink("source", "Bundle", "expression", "amount"),
                ShaderGraphLink("expression", "Out", "out", SurfaceOutputs.ALPHA),
            ),
        )
        assertTrue(ShaderGraphCompiler.compile(graph).diagnostics.any { it.problem == ShaderProblem.TYPE_MISMATCH })
        assertTrue(ShaderGraphCompiler.compilePreview(graph).diagnostics.any { it.problem == ShaderProblem.TYPE_MISMATCH })
    }

    @Test
    fun `color conversion preserves opacity and user keys remain distinct portable GLSL identifiers`() {
        assertEquals("vec4(rgb, 1.0)", coerce("rgb", ShaderType.VEC3, ShaderType.COLOR))
        val keys = listOf("Цвет", "_p", "a__b", "a-b", "a+b", "ab", "a_b", "u_41", "A")
        for (encoded in listOf(keys.map(::propertyUniform), keys.map(::outputIdentifier))) {
            assertEquals(keys.size, encoded.toSet().size)
            assertTrue(encoded.all { name -> "__" !in name && name.all { it.code < 128 && (it.isLetterOrDigit() || it == '_') } })
        }
    }
}
