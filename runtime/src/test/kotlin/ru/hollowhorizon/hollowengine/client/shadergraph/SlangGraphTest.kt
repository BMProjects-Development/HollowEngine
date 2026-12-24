package ru.hollowhorizon.hollowengine.client.shadergraph

import kotlin.test.*

class SlangGraphTest {
    private val templates = listOf(ShaderGraphTemplates.PARTICLE, ShaderGraphTemplates.MESH, ShaderGraphTemplates.RIBBON)

    private fun graph(node: ShaderGraphNode, offset: Boolean = false) = ShaderGraph(
        nodes = listOf(node, ShaderGraphNode("output", ShaderNodeLibrary.SURFACE_OUTPUT)),
        links = buildList {
            add(ShaderGraphLink(node.id, "Out", "output", SurfaceOutputs.COLOR))
            if (offset) add(ShaderGraphLink(node.id, "Out", "output", SurfaceOutputs.VERTEX_OFFSET))
        },
    )

    @Test
    fun `all builtins including derivatives and texture reroutes compile together for previews`() {
        val nodes = ShaderNodeTypes.all.filter { it.master == null }.mapIndexed { i, kind ->
            val options = if (kind.id == ShaderNodeLibrary.PROPERTY) mapOf("property" to "amount") else emptyMap()
            ShaderGraphNode("n$i", kind.id, options = options, preview = true)
        }
        val graph = ShaderGraph(
            nodes = nodes + ShaderGraphNode("out", ShaderNodeLibrary.SURFACE_OUTPUT),
            properties = listOf(ShaderGraphProperty("amount", ShaderType.VEC3)),
        )
        val preview = ShaderGraphCompiler.compilePreview(graph)
        assertEquals(emptyList(), preview.diagnostics)
        assertEquals(nodes.size + 1, preview.previewIndex.size)
        val fragment = ShaderGraphTemplates.preview(preview)
        assertContains(fragment, "void main(")
        assertContains(fragment, "dFdx(")
        assertFalse("PreviewScreen" in fragment)
        assertContains(fragment, "textureSize(")
        assertFalse("= textureSize((profile" in fragment)
        assertContains(ShaderGraphTemplates.previewVertex(preview), "heGraph(")
        assertFalse("layout(binding" in fragment)
        assertFalse("_major)" in fragment)
        assertFalse("#version 450" in fragment)
    }

    @Test
    fun `custom parameters become typed pins and file functions are isolated`() {
        val node = ShaderGraphNode("a", ShaderNodeLibrary.SLANG_FILE)
        val other = node.copy(id = "b")
        val graph = graph(node, offset = true)
        val code = ShaderGraphCompiler.compile(graph)
        assertEquals(ShaderType.VEC2, code.types.input("a", "uv"))
        assertEquals(ShaderType.FLOAT, code.types.input("a", "time"))
        assertTrue(ShaderInput.TIME in code.inputs)
        assertEquals(emptyList(), code.diagnostics)
        for (template in templates) {
            val result = ShaderGraphTemplates.surface(code, template)
            for (stage in listOf(result.vertex, result.fragment)) {
                assertEquals(1, Regex("void main\\(").findAll(stage).count())
                assertContains(stage, "sin(")
                assertFalse("//#" in stage)
            }
        }
        val preview = ShaderGraphCompiler.compilePreview(graph.copy(nodes = graph.nodes + other))
        assertContains(ShaderGraphTemplates.preview(preview), "void main(")
    }

    @Test
    fun `a Slang function takes samplers and structs and writes a real uniform block in both stages`() {
        val body = """
            struct Sample { float3 tint; };
            Sample s;
            s.tint = tex.SampleLevel(uv, 0).rgb;
            return s.tint * he.tint.rgb;
        """.trimIndent()
        val node = ShaderGraphNode("a", ShaderNodeLibrary.SLANG_INLINE,
            options = mapOf("parameters" to "Sampler2D tex, float2 uv", "body" to body))
        val graph = graph(node, offset = true).withNode(ShaderGraphNode("constant", ShaderNodeLibrary.SLANG_CONSTANT, options = mapOf("name" to "tint")))
        assertEquals(graph, ShaderGraphFormat.read(ShaderGraphFormat.write(graph)))
        val code = ShaderGraphCompiler.compile(graph)
        assertEquals(ShaderType.TEXTURE, code.types.input("a", "tex"))
        val result = ShaderGraphTemplates.surface(code, ShaderGraphTemplates.MESH)
        for (stage in listOf(result.vertex, result.fragment)) {
            assertContains(stage, "layout(std140) uniform block_HEGraphConstants_0")
            assertContains(stage, "textureLod(")
            assertFalse("layout(binding" in stage)
        }
    }

    @Test
    fun `Slang diagnostics belong to the bad node and invalid resources never reach the filesystem`() {
        fun failure(kind: String, option: String, value: String): ShaderDiagnostic {
            val graph = graph(ShaderGraphNode("bad", kind, options = mapOf(option to value)))
            val preview = ShaderGraphCompiler.compilePreview(graph)
            return assertFailsWith<SlangFailure> { ShaderGraphTemplates.preview(preview) }.diagnostic
        }
        val bad = failure(ShaderNodeLibrary.SLANG_INLINE, "body", "return unknownVariable;")
        assertContains(bad.detail, "unknownVariable")
        assertEquals("bad", bad.node)
        for (path in listOf("minecraft:../test.slang", "project:missing.slang", "project:bad.txt", "C:\\bad")) {
            assertEquals("bad", failure(ShaderNodeLibrary.SLANG_FILE, "file", path).node)
        }
        for (text in listOf("#include \"x\"", "import unsafe;", "__target_intrinsic(glsl)")) {
            assertContains(failure(ShaderNodeLibrary.SLANG_INLINE, "body", text).detail, "self-contained")
        }
    }

    @Test
    fun `typed pins accept only supported unique declarations`() {
        val kind = requireNotNull(ShaderNodeTypes.of(ShaderNodeLibrary.SLANG_INLINE))
        for (params in listOf("float x, float3 x", "void p", "float 2x", "float x;")) {
            val node = kind.prototype.copy(options = mapOf("parameters" to params))
            assertEquals(ShaderProblem.SLANG_ERROR, kind.problem(node)?.problem)
        }
        assertTrue(kind.inputs(kind.prototype.copy(options = mapOf("parameters" to ""))).isEmpty())
    }

    @Test
    fun `graphs declare named constants and snapshots follow each program layout`() {
        fun constant(name: String) = ShaderGraphNode(name, ShaderNodeLibrary.SLANG_CONSTANT, options = mapOf("name" to name))
        val graph = graph(constant("tint")).copy(nodes = graph(constant("tint")).nodes + (0..70).map { constant("field$it") })
        val code = ShaderGraphCompiler.compile(graph)
        assertEquals(72, code.constants.size)
        val before = ShaderGraphTemplates.surface(code, templates.first()).fragment
        assertContains(before, "block_HEGraphConstants")
        try {
            ShaderGraphConstants.set("tint", 1f, 2f, 3f, 4f)
            val snapshot = ShaderGraphConstants.snapshot
            ShaderGraphConstants.set("tint", 1f, 2f, 3f, 4f)
            assertSame(snapshot, ShaderGraphConstants.snapshot)
            ShaderGraphConstants.set("tint", 5f)
            assertEquals(listOf(1f, 2f, 3f, 4f), snapshot.pack(listOf("field1", "tint")).takeLast(4))
            assertEquals(listOf(5f, 0f, 0f, 0f), ShaderGraphConstants.snapshot.pack(code.constants).take(4))
            assertEquals(before, ShaderGraphTemplates.surface(code, templates.first()).fragment)
            assertFailsWith<IllegalArgumentException> { ShaderGraphConstants.set("bad name", 0f) }
            assertEquals(ShaderProblem.SLANG_ERROR, ShaderGraphCompiler.compile(graph(constant("bad name"))).diagnostics.single().problem)
        } finally {
            ShaderGraphConstants.clear("tint")
        }
    }

    @Test
    fun `typed scripted nodes coexist with legacy addon expression emitters`() {
        val typed = shaderNode("test:typed", ShaderNodeCategory.MATH) {
            slangFunction("float2 uv, float time", ShaderType.VEC3, "return float3(uv, sin(time));")
        }
        val old = shaderNode("test:old", ShaderNodeCategory.MATH) {
            val color = input("Color", type = ShaderPinType.VEC3)
            val tex = input("Texture", type = ShaderPinType.TEXTURE, fallback = ShaderInput.MAIN_TEXTURE)
            output("Out", ShaderPinType.VEC3) {
                "mix(${color.code}, texture(${tex.code}, vec2(0.5)).rgb, fract(0.5))"
            }
        }
        ShaderNodeTypes.register(typed).use {
            ShaderNodeTypes.register(old).use {
                val base = graph(ShaderGraphNode("old", old.id))
                val graph = base.copy(
                    nodes = base.nodes + ShaderGraphNode("new", typed.id),
                    links = base.links + ShaderGraphLink("new", "Out", "old", "Color"),
                )
                val code = ShaderGraphCompiler.compile(graph)
                assertTrue(code.diagnostics.isEmpty())
                assertEquals(ShaderType.VEC3, code.types.output("new", "Out"))
                val source = ShaderGraphTemplates.surface(code, templates.first()).fragment
                assertContains(source, "sin(")
                assertContains(source, "texture(")
                assertContains(source, "mix(")
            }
        }
    }

    @Test
    fun `Slang expression constructors infer width and a pin edit preserves links while incomplete`() {
        val expression = ShaderExpression.parse("float4(float3(uv, frac(time)), 1)")
        assertNull(expression.error)
        assertEquals(4, expression.width { if (it == "uv") 2 else 1 })
        val node = ShaderGraphNode("node", ShaderNodeLibrary.SLANG_INLINE)
        val base = graph(node)
        val connected = base.copy(
            nodes = base.nodes + ShaderGraphNode("timer", "hollowengine:input/time"),
            links = base.links + ShaderGraphLink("timer", "Time", "node", "time"),
        )
        val partial = connected.withOption("node", "parameters", "float time, float")
        assertEquals(connected.links, partial.links)
        val updated = partial.withOption("node", "parameters", "float time, float2 uv")
        assertEquals(connected.links, updated.links)
        assertNull(updated.withOption("node", "parameters", "float2 uv").linkInto("node", "time"))
    }

    @Test
    fun `changing an inline function changes the compiled program and repairs a failed preview`() {
        val graph = graph(ShaderGraphNode("a", ShaderNodeLibrary.SLANG_INLINE))
        fun build(body: String) = ShaderGraphTemplates.preview(
            ShaderGraphCompiler.compilePreview(graph.withOption("a", "body", body))
        )
        val a = build("return float3(uv, time);")
        assertFailsWith<SlangFailure> { build("return float3(") }
        val b = build("return float3(uv, sin(time));")
        assertNotEquals(a, b)
        assertEquals(a, build("return float3(uv, time);"))
    }

    @Test
    fun `old expression spelling survives Slang including floor modulo and two argument atan`() {
        val node = ShaderGraphNode("a", ShaderNodeLibrary.EXPRESSION, options = mapOf(
            "expression" to "vec3(mod(uv.x - 1, 0.3), atan(uv.y, uv.x), mix(fract(uv.x), uv.y, 0.5))",
        ))
        val code = ShaderGraphCompiler.compile(graph(node))
        assertContains(code.fragment.text, "sg_mod(")
        assertContains(ShaderGraphTemplates.surface(code, templates.first()).fragment, "floor(")
    }
}
