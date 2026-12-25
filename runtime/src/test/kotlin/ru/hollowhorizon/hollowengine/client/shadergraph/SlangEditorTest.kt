package ru.hollowhorizon.hollowengine.client.shadergraph

import ru.hollowhorizon.hollowengine.client.ui.UiDragItem
import ru.hollowhorizon.hollowengine.client.ui.graph.GraphEditorController
import ru.hollowhorizon.hollowengine.client.ui.graph.GraphEditorState
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDrag
import ru.hollowhorizon.hollowengine.client.ui.ide.files.EditorLanguageService
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeShaderGraphDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.shape.SvgFileParser
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiCompletionContext
import ru.hollowhorizon.hollowengine.client.utils.IconHelper
import ru.hollowhorizon.hollowengine.common.scripting.ide.SlangScriptingAnalyzer
import ru.hollowhorizon.hollowengine.common.scripting.ide.LocalCompletionAnalyzer
import ru.hollowhorizon.hollowengine.common.scripting.ide.SlangFileAnalyzer
import ru.hollowhorizon.hollowengine.common.scripting.ide.CompletionItem
import ru.hollowhorizon.hollowengine.common.scripting.ide.TokenType
import kotlin.test.*

class SlangEditorTest {
    private val source = "test:shaders/pins.slang"
    private val inline = ShaderGraphNode("n", ShaderNodeLibrary.SLANG_INLINE)
    private val master = ShaderGraphNode("out", ShaderNodeLibrary.SURFACE_OUTPUT)
    private fun file(name: String) = ShaderGraphNode("n", ShaderNodeLibrary.SLANG_FILE,
        options = mapOf("file" to source, "function" to name))

    @Test
    fun `file and field share a lossless lexer even while typing`() {
        val text = "/* float bogus() {\r\n} */\r\nfloat3 test(float2 uv) { return sin(uv.x + .7e-2f); } // x\r\n"
        val tokens = SlangScriptingAnalyzer.tokens(text).toList()
        assertEquals(text, tokens.joinToString("") { text.substring(it.start, it.end) })
        assertEquals(TokenType.COMMENT, tokens.first().kind)
        for ((word, kind) in mapOf("float3" to TokenType.CLASS, "test" to TokenType.FUNCTION,
            "return" to TokenType.KEYWORD, ".7e-2f" to TokenType.NUMERIC_LITERAL, "x" to TokenType.FIELD)) {
            assertEquals(kind, tokens.first { it.text == word }.kind)
        }
        val analyzer = EditorLanguageService("slang").analyzer
        assertIs<SlangFileAnalyzer>(analyzer)
        val lines = analyzer.highlight("test.slang", text, 0)
        assertEquals(text.lines(), lines.map { line -> line.spans.joinToString("") { it.first } })
        assertEquals(TokenType.COMMENT, lines[1].spans.first().second.color)
        assertEquals(TokenType.COMMENT, SlangScriptingAnalyzer.tokens("/* unfinished").single().kind)
        assertEquals(TokenType.STRING, SlangScriptingAnalyzer.tokens("\"unfinished").single().kind)
        assertEquals(SLANG_ICON, IconHelper.forFile("assets/test/TEST.SLANG").toString())
    }

    @Test
    fun `file palette uses theme colors for declarations and intrinsics`() {
        val line = "float shift(float2 uv) { float j = sin(uv.x); return j; }"
        val colors = SlangScriptingAnalyzer.highlight("x.slang", line, 0).single().spans.toMap()
        val names = listOf("float", "shift", "uv", "j", "sin", "x", "return")
        assertTrue(names.all { colors.getValue(it).colorOverride == null })
        assertEquals(listOf(TokenType.KEYWORD, TokenType.FUNCTION, TokenType.PARAMETER, TokenType.VARIABLE,
            TokenType.EXTENSION_RECEIVER, TokenType.FIELD, TokenType.KEYWORD), names.map { colors.getValue(it).color })
        assertNotEquals(colors.getValue("shift").color.toKool(), colors.getValue("sin").color.toKool())
        val icon = assertNotNull(javaClass.getResource("/assets/hollowengine/textures/gui/icons/files/slang.svg"))
        assertEquals(6, SvgFileParser.parse(icon.readText()).elements.size)
    }

    @Test
    fun `slang constructors members and user functions keep their colors across comments`() {
        val source = """
            float3 spectrum(float2 uv) { return float3(lerp /* mix */ (uv . x, 1.0, sin(uv.y))); }
            float sin(float v) { return v; }
            float3 jitter(float2 uv) { return spectrum(uv) + obj.lerp(uv); }
        """.trimIndent()
        val spans = SlangScriptingAnalyzer.highlight("x.slang", source, 0).flatMap { it.spans }
        fun colors(word: String) = spans.filter { it.first == word }.map { it.second.color }
        assertEquals(listOf(TokenType.KEYWORD, TokenType.CLASS, TokenType.KEYWORD), colors("float3"))
        assertEquals(listOf(TokenType.EXTENSION_RECEIVER, TokenType.METHOD), colors("lerp"))
        assertEquals(listOf(TokenType.FIELD), colors("x"))
        assertEquals(List(2) { TokenType.FUNCTION }, colors("sin"))
        assertEquals(List(2) { TokenType.FUNCTION }, colors("spectrum"))
        assertEquals(listOf(TokenType.NUMERIC_LITERAL), colors("1.0"))
    }

    @Test
    fun `file completions respect scope comments and existing parentheses`() {
        fun complete(source: String): List<CompletionItem> {
            val items = mutableListOf<CompletionItem>()
            EditorLanguageService("slang").analyzer.completions("x.slang", source.replace("|", ""), source.indexOf('|')) {
                items.addAll(it)
            }
            return items
        }
        val head = "float burst(float y) { return y; }\nfloat shift(float2 uv) { float j = 0; { float temp; } "
        val names = complete(head + "return |; }").map { it.name }
        assertTrue(names.containsAll(listOf("burst", "uv", "j", "sin", "float4")))
        assertFalse("y" in names || "temp" in names)
        assertEquals("burst", complete(head + "bu|(j); }").single { it.name == "burst" }.insert)
        assertTrue(complete(head + "/* bu| */").isEmpty())
        assertTrue(complete(head + "// bu|").isEmpty())
        assertTrue(complete(head + "\"bu|\"").isEmpty())
        val fields = complete(head + "uv.|").map { it.name }
        assertTrue("xy" in fields && "z" !in fields && "w" !in fields)
        assertTrue(complete(head + "he.|").isEmpty())
        val graph = assertNotNull(slangInsight(emptyList(), listOf("tint", "speed")).completions)
        assertEquals(setOf("tint", "speed"), graph.complete(UiCompletionContext("he.", 3)).map { it.label }.toSet())
        assertEquals("shade", complete("struct Box<T> { T shade; }; Box<float3> b; b.|").single().name)
        assertTrue(complete("TexturePretender obj; obj.|").isEmpty())
        assertTrue(complete("Texture2D<float4> tex; tex.|").any { it.name == "Sample" })
        val fn = complete("T mixValue<T>(T a, T b) { return a; } |").single { it.name == "mixValue" }
        assertEquals("(T a, T b)", assertIs<CompletionItem.Declaration>(fn).middle)
    }

    @Test
    fun `only imported modules and their dependencies contribute to the current file`() {
        val modules = mapOf(
            "palette" to "import test.base; float3 tint(float3 c) { return c; }",
            "base" to "import test.palette; struct Data { float amount; };",
            "other" to "float hidden(float x) { return x; }",
        )
        try {
            modules.forEach { (name, source) -> ShaderMaterials.slangChanged("test:shaders/$name.slang", source) }
            val text = "import test.palette; Data value; "
            val analyzer = assertIs<LocalCompletionAnalyzer>(EditorLanguageService("slang").analyzer)
            val items = analyzer.candidates(text, text.length)
            assertTrue(items.any { it.name == "tint" })
            assertFalse(items.any { it.name == "hidden" })
            val field = text + "value."
            assertEquals("amount", analyzer.candidates(field, field.length).single().name)
            assertFailsWith<IllegalArgumentException> { ShaderMaterials.slangSource("test:shaders/palette.slang") }
            ShaderMaterials.slangChanged("test:shaders/base.slang", "float scale(float x) { return x * 2.0; }")
            val source = ShaderMaterials.slangSource("test:shaders/palette.slang")
            assertContains(source, "float scale(")
            assertFalse("import " in source)
        } finally {
            modules.keys.forEach { ShaderMaterials.slangChanged("test:shaders/$it.slang", removed = true) }
        }
    }

    @Test
    fun `renaming default inline pins preserves implicit inputs and expression types`() {
        val graph = ShaderGraph(nodes = listOf(inline, master)).withLink("n", "Out", "out", SurfaceOutputs.COLOR)
            .editSlangPin("n", false, "uv", SlangPin(ShaderType.VEC2, "coords"))
            .editSlangPin("n", false, "time", SlangPin(ShaderType.FLOAT, "clockTime"))
        val code = ShaderGraphCompiler.compile(ShaderGraphFormat.read(ShaderGraphFormat.write(graph)))
        assertEquals(emptyList(), code.diagnostics)
        assertContains(code.fragment.text, "evaluate(sg_uv, sg_time)")

        val renamed = graph.addSlangPin("n", false, ShaderType.FLOAT)
            .withPinExpression("n", "value1", "float2(1, 2)")
            .withOption("n", "exprType.value1", "float2")
            .editSlangPin("n", false, "value1", SlangPin(ShaderType.FLOAT, "time"))
        val node = assertNotNull(renamed.node("n"))
        assertEquals("float2", node.options["exprType.time"])
        assertNull(node.options["exprType.value1"])
        assertNull(node.slangInput(SlangPin(ShaderType.FLOAT, "time")).fallback)
        val removed = renamed.editSlangPin("n", false, "time", null)
        assertNull(removed.node("n")?.options?.get("exprType.time"))
    }

    @Test
    fun `presets compile for each target and survive renaming and serialization`() {
        for (target in ShaderTarget.entries) {
            val post = target == ShaderTarget.POST
            val output = if (post) master.copy(type = ShaderNodeLibrary.POST_OUTPUT) else master
            val sources = target.inputs.filter { it.slangPreset != null }
            var graph = ShaderGraph(target = target, nodes = listOf(inline, output))
                .withOption("n", "parameters", "")
                .withLink("n", "Out", "out", if (post) PostOutputs.COLOR else SurfaceOutputs.COLOR)
            for (source in sources) graph = graph.addSlangPin("n", false, source.type, source)
            graph = graph.editSlangPin("n", false, "time", SlangPin(ShaderType.FLOAT, "clockTime"))
            val restored = ShaderGraphFormat.read(ShaderGraphFormat.write(graph))
            val code = ShaderGraphCompiler.compile(restored)
            assertEquals(emptyList(), code.diagnostics)
            assertTrue(code.inputs.containsAll(sources))
            val shader = if (post) ShaderGraphTemplates.post(code) else ShaderGraphTemplates.surface(code, ShaderGraphTemplates.MESH)
            assertContains(shader.fragment, "void main(")
        }
    }

    @Test
    fun `out starter can be renamed and removed without touching authored code`() {
        val body = "/*\nresult1 = 0.0;\n*/\n$SLANG_BODY"
        val graph = ShaderGraph(nodes = listOf(inline)).withOption("n", "body", body)
            .addSlangPin("n", true, ShaderType.FLOAT)
            .addSlangPin("n", true, ShaderType.FLOAT)
            .editSlangPin("n", true, "result1", SlangPin(ShaderType.FLOAT, "opacity"))
        assertEquals("result2 = 0.0;\nopacity = 0.0;\n$body", graph.node("n")?.options?.get("body"))
        val removed = graph.editSlangPin("n", true, "opacity", null).editSlangPin("n", true, "result2", null)
        assertEquals(body, removed.node("n")?.options?.get("body"))
        val authored = graph.withOption("n", "body", body).editSlangPin("n", true, "result2", null)
        assertEquals(body, authored.node("n")?.options?.get("body"))
    }

    @Test
    fun `typed inline pins include out values and sampler methods and compile after creation`() {
        val graph = ShaderGraph(nodes = listOf(inline, master))
            .addSlangPin("n", false, ShaderType.TEXTURE)
            .addSlangPin("n", true, ShaderType.VEC3)
            .withLink("n", "result1", "out", SurfaceOutputs.COLOR)
        val node = assertNotNull(graph.node("n"))
        val contributor = assertNotNull(slangInsight(node.inlineSignature()!!.arguments).completions)
        fun names(code: String) = contributor.complete(UiCompletionContext(code, code.length)).map { it.label }
        assertTrue(names("").containsAll(listOf("uv", "time", "value1", "result1")))
        assertTrue("SampleLevel" in names("value1."))
        val code = ShaderGraphCompiler.compile(graph)
        assertEquals(emptyList(), code.diagnostics)
        assertContains(ShaderGraphTemplates.surface(code, ShaderGraphTemplates.MESH).fragment, "void main(")
    }

    @Test
    fun `only compatible top-level definitions are offered and overloads are distinct`() {
        val parsed = SlangFile("""
            /* float ignored(float a) { } */
            struct State { float member(float x) { return x; } };
            float proto(float x);
            void none() {}
            float bad(State x) { return 1; }
            float sampleA(float x) { return x; }
            float3 sampleA(
                const in float2 uv, /* skip */ float time
            ) { return float3(uv,time); }
            float4 readTex(Sampler2D tex, float2 uv) { return tex.Sample(uv); }
        """.trimIndent())
        assertEquals(listOf("sampleA(float)", "sampleA(float2, float)", "readTex"), parsed.functions.map(parsed::selector))
        for (fn in parsed.functions) assertEquals(fn, parsed.select(mapOf("function" to parsed.selector(fn))))
        assertEquals(ShaderType.TEXTURE, parsed.functions.last().inputs.first().type)
        assertNull(parsed.select(mapOf("function" to "unknown")))
    }

    @Test
    fun `dropping a file positions the node under the pointer and the function menu changes pins`() {
        val doc = HollowIdeShaderGraphDocument(ShaderGraphFormat.write(ShaderGraph(nodes = listOf(master))).encodeToByteArray())
        val controller = GraphEditorController("test", GraphEditorState())
        controller.canvas = UiRect(100f, 50f, 900f, 800f)
        controller.view.panX = 25f
        controller.view.panY = -30f
        val item = UiDragItem(HollowIdeFileDrag("assets/test/shaders/pins.slang"))
        assertTrue(dropSlang(doc, controller, item, 350f, 310f))
        val added = doc.graph.nodes.last()
        assertEquals(source, added.slangLocation)
        assertEquals(225f, added.x)
        assertEquals(290f, added.y)
        assertEquals("tint", added.options["function"])
        val kind = requireNotNull(ShaderNodeTypes.of(added.type))
        assertEquals(listOf("uv", "time", "state"), kind.inputs(added).map { it.name })
        assertEquals(listOf("file", "function"), kind.options.map { it.name })
        val menu = requireNotNull(controller.menu)
        assertEquals(3, menu.items.size)
        menu.items[1].onClick()
        val split = doc.graph.nodes.last()
        assertEquals(listOf("first", "second"), kind.outputs(split).map { it.name })
        val types = ShaderGraphCompiler.compile(doc.graph).types
        for (collapsed in listOf(false, true)) {
            val box = ShaderNodeLayout.of(doc.graph, split.copy(collapsed = collapsed), kind, types)
            assertEquals(setOf("uv", "first", "second"), box.pins.map { it.name }.toSet())
        }
        assertTrue(doc.history.undo())
        assertEquals(added, doc.graph.nodes.last())
        assertTrue(doc.history.undo())
        assertEquals(listOf(master), doc.graph.nodes)
        assertFalse(dropSlang(HollowIdeShaderGraphDocument(doc.encode(), true), controller, item, 0f, 0f))
    }

    @Test
    fun `source invalidation rebuilds affected programs and keeps other sources cached`() {
        val location = "test:materials/refresh.material"
        val other = ShaderGraphNode("other", ShaderNodeLibrary.SLANG_FILE)
        val before = other.slangFile
        val graph = ShaderGraph(nodes = listOf(file("tint"), master))
        try {
            ShaderMaterials.changed(location, graph)
            val oldCode = assertNotNull(ShaderMaterials.code(location))
            val oldSource = assertNotNull(file("tint").slangFile)
            val revision = ShaderMaterials.slangVersion
            assertContains(ShaderMaterials.slangChanged(source), location)
            assertNotSame(revision, ShaderMaterials.slangVersion)
            assertNotSame(oldCode, ShaderMaterials.code(location))
            assertNotSame(oldSource, file("tint").slangFile)
            assertSame(before, other.slangFile)
        } finally {
            ShaderMaterials.changed(location, null)
            ShaderMaterials.slangChanged(source, removed = true)
        }
    }

    @Test
    fun `only Slang assets are accepted`() {
        assertNull(slangDropLocation(UiDragItem(HollowIdeFileDrag("assets/foo/x.slang", true))))
        for (path in listOf("scripts/test.slang", "data/ns/x.slang", "assets/ns/x.material",
            "assets/test.slang", "assets/ns/../x.slang", "assets/bad space/x.slang")) {
            assertNull(slangDropLocation(UiDragItem(HollowIdeFileDrag(path))), path)
        }
    }

    @Test
    fun `signature inferred from file overrides stale metadata and function switch cleans orphan wires`() {
        val legacy = file("tint").let { it.copy(options = it.options + mapOf("parameters" to "float x", "result" to "float")) }
        val graph = ShaderGraph(nodes = listOf(legacy, master, ShaderGraphNode("state", ShaderNodeLibrary.SLANG_CONSTANT)))
            .withLink("state", "Out", "n", "state").withLink("n", "Out", "out", SurfaceOutputs.COLOR)
        val code = ShaderGraphCompiler.compile(graph)
        assertEquals(emptyList(), code.diagnostics)
        assertEquals(ShaderType.VEC4, code.types.input("n", "state"))
        assertEquals(ShaderType.VEC3, code.types.output("n", "Out"))
        assertTrue(graph.withOption("n", "function", "split").links.isEmpty())
        assertEquals(graph.links, graph.withOption("n", "file", "test:missing.slang").links)
    }

    @Test
    fun `renaming inline pins updates links values and code but leaves member names and comments`() {
        val graph = ShaderGraph(nodes = listOf(inline, master, ShaderGraphNode("t", "hollowengine:input/time")))
            .withOption("n", "body", "// time\nreturn float3(uv, time + s.time);")
            .withLink("t", "Time", "n", "time").withValue("n", "time", listOf(2f))
            .withLink("n", "Out", "out", SurfaceOutputs.COLOR)
        val changed = graph.editSlangPin("n", false, "time", SlangPin(ShaderType.FLOAT, "speed"))
            .editSlangPin("n", true, "Out", SlangPin(ShaderType.VEC3, "rgb"))
        val n = requireNotNull(changed.node("n"))
        assertEquals("// time\nreturn float3(uv, speed + s.time);", n.options["body"])
        assertEquals(listOf(2f), n.values["speed"])
        assertEquals("rgb", changed.links.last().output)
        assertEquals("speed", changed.links.first().input)
        assertEquals(changed, changed.editSlangPin("n", false, "uv", SlangPin(ShaderType.FLOAT, "speed")))
        assertEquals(changed, changed.editSlangPin("n", true, "rgb", null))
        assertEquals(1, changed.editSlangPin("n", false, "speed", null).links.size)
    }

    @Test
    fun `multiple outputs share one native call across graph pins including void and inout`() {
        val changed = ShaderGraph(nodes = listOf(inline, master))
            .addSlangPin("n", false, ShaderType.FLOAT)
            .addSlangPin("n", true, ShaderType.FLOAT)
            .withOption("n", "body", "result1 = value1 + time; return float3(uv, result1);")
            .editSlangPin("n", true, "result1", SlangPin(ShaderType.FLOAT, "alpha"))
        val n = requireNotNull(changed.node("n"))
        for ((node, color, alpha) in listOf(Triple(n, "Out", "alpha"), Triple(file("split"), "first", "second"),
            Triple(file("shade"), "Out", "amount"))) {
            val graph = ShaderGraph(nodes = listOf(node, master))
                .withLink("n", color, "out", SurfaceOutputs.COLOR)
                .withLink("n", alpha, "out", SurfaceOutputs.ALPHA)
                .withLink("n", color, "out", SurfaceOutputs.VERTEX_OFFSET)
            assertEquals(graph, ShaderGraphFormat.read(ShaderGraphFormat.write(graph)))
            val code = ShaderGraphCompiler.compile(graph)
            assertEquals(emptyList(), code.diagnostics)
            assertEquals(1, code.fragment.functions.size)
            assertEquals(1, code.vertex.functions.size)
            val stages = ShaderGraphTemplates.surface(code, ShaderGraphTemplates.MESH)
            assertContains(stages.fragment, "void main(")
            assertContains(stages.vertex, "void main(")
            assertContains(ShaderGraphTemplates.preview(ShaderGraphCompiler.compilePreview(graph)), "void main(")
        }
    }
}
