package ru.hollowhorizon.hollowengine.client.shadergraph

import net.minecraft.network.chat.Component
import net.minecraft.server.packs.PackLocationInfo
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.PathPackResources
import net.minecraft.server.packs.repository.PackSource
import net.minecraft.server.packs.resources.MultiPackResourceManager
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.util.Optional
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeShaderGraphDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph.addNodeItems
import kotlin.test.*

class ShaderFunctionsTest {
    private val saved = linkedSetOf<String>()
    private val material = "test:materials/function.material"
    private val file = "test:shaders/effects/fade.slang"
    private val function = "test:shaders/effects/glow.shadergraph"

    private fun save(path: String, text: String): Set<String> {
        saved += path
        return ShaderMaterials.slangChanged(path, text)
    }

    @AfterTest
    fun cleanup() {
        ShaderMaterials.changed(material, null)
        saved.forEach { ShaderMaterials.slangChanged(it, removed = true) }
    }

    private fun call(type: String) = ShaderGraph(
        nodes = listOf(ShaderGraphNode("n", type), ShaderGraphNode("out", ShaderNodeLibrary.SURFACE_OUTPUT)),
        links = listOf(ShaderGraphLink("n", "Out", "out", SurfaceOutputs.COLOR)),
    )

    private fun compile(graph: ShaderGraph): ShaderGraphCode {
        assertEquals(graph, ShaderGraphFormat.read(ShaderGraphFormat.write(graph)))
        val code = ShaderGraphCompiler.compile(graph)
        assertEquals(emptyList(), code.diagnostics)
        ShaderGraphTemplates.surface(code, ShaderGraphTemplates.MESH)
        val preview = ShaderGraphCompiler.compilePreview(graph)
        assertEquals(emptyList(), preview.diagnostics)
        ShaderGraphTemplates.preview(preview)
        ShaderGraphTemplates.previewVertex(preview)
        return code
    }

    @Test
    fun `a Minecraft resource reload discovers both function formats before opening an example material`() {
        val directory = Path.of(requireNotNull(javaClass.getResource("/assets/hollowengine/materials/examples")).toURI())
        val pack = PathPackResources(PackLocationInfo("shader-test", Component.literal("shader-test"),
            PackSource.DEFAULT, Optional.empty()), directory.parent.parent.parent.parent)
        MultiPackResourceManager(PackType.CLIENT_RESOURCES, listOf(pack)).use { manager ->
            try {
                ShaderMaterials.reload(manager)
                val graph = assertNotNull(ShaderMaterials.read("hollowengine:materials/examples/pulse_waves.material"))
                assertNull(ShaderMaterials.read("hollowengine:shaders/graph/pulse.shadergraph"))
                val code = compile(graph)
                assertTrue(ShaderInput.TIME in code.inputs)
                assertTrue(ShaderInput.UV in code.inputs)
                assertEquals(listOf("speed"), code.properties.map { it.name })
            } finally {
                ShaderMaterials.clear()
            }
        }
    }

    @Test
    fun `builtins accept Slang parameters and a wire temporarily overrides the expression`() {
        val graph = call("hollowengine:math/multiply")
            .withPinExpression("n", "A", "float3(uv, sin(time))")
            .withPinExpression("n", "B", "scale + 0.1")
            .copy(properties = listOf(ShaderGraphProperty("scale")))
        val code = compile(graph)
        assertEquals(ShaderType.VEC3, code.types.input("n", "A"))
        assertTrue(ShaderInput.TIME in code.inputs)
        val renamed = graph.withPropertyChanged("scale", ShaderGraphProperty("strength"))
        assertEquals("strength + 0.1", renamed.node("n")?.pinExpression("B"))
        val wired = renamed.withNode(ShaderGraphNode("arg", ShaderNodeLibrary.PROPERTY,
            options = mapOf("property" to "strength"))).withLink("arg", "Out", "n", "A")
        assertFalse(ShaderInput.TIME in compile(wired).inputs)
        assertTrue(ShaderInput.TIME in compile(wired.withoutLinkInto("n", "A")).inputs)
    }

    @Test
    fun `vector expressions keep their shape before coercion and explicit widths support arbitrary Slang`() {
        val graph = call("hollowengine:math/multiply")
            .withNode(ShaderGraphNode("tint", ShaderNodeLibrary.SLANG_CONSTANT, options = mapOf("name" to "tint")))
            .withPinExpression("n", "A", "he.tint.xyz")
            .withPinExpression("n", "B", "uv")
        val code = compile(graph)
        assertEquals(ShaderType.VEC3, code.types.input("n", "A"))
        assertContains(code.fragment.text, "float3(heNode1::evaluate(sg_uv), 0.0)")
        val typed = graph.withPinExpression("n", "A", "he.tint * sin(time)")
            .withOption("n", "exprType.A", "float4")
        assertEquals(ShaderType.VEC4, compile(typed).types.input("n", "A"))
        assertNull(typed.withPinExpression("n", "A", null).node("n")?.options?.get("exprType.A"))
    }

    @Test
    fun `master expressions contribute their inputs to both shader stages and previews`() {
        val graph = ShaderGraph(nodes = listOf(ShaderGraphNode("out", ShaderNodeLibrary.SURFACE_OUTPUT)))
            .withNode(ShaderGraphNode("tint", ShaderNodeLibrary.SLANG_CONSTANT, options = mapOf("name" to "tint")))
            .withPinExpression("out", SurfaceOutputs.COLOR, "float3(uv, 1.0) * he.tint.xyz")
            .withPinExpression("out", SurfaceOutputs.VERTEX_OFFSET, "float3(sin(time), 0, 0)")
        val code = compile(graph)
        assertTrue(ShaderInput.TIME in code.inputs)
        assertTrue(SurfaceOutputs.VERTEX_OFFSET in code.linkedOutputs)
        assertTrue(ShaderGraphCompiler.compile(graph.withPinExpression("out", SurfaceOutputs.COLOR, "0; return 1"))
            .diagnostics.any { it.problem == ShaderProblem.SLANG_ERROR })
    }

    @Test
    fun `only the reserved root contributes overloads to the hierarchical menu`() {
        val source = "float fade(float x) { return x * x; }\nfloat3 fade(float3 rgb) { return rgb; }"
        save(file, source)
        save("test:effects/shaders/fade.slang", source)
        val entries = ShaderMaterials.functions.values.filter { it.location.startsWith("test:") }
        assertEquals(2, entries.size)
        assertTrue(entries.all { it.location == file })
        val menu = addNodeItems(ShaderTarget.SURFACE) {}.last()
        val leaf = listOf("test", "effects", "fade.slang").fold(menu) { parent, label ->
            parent.children.orEmpty().single { it.label == label }
        }
        assertEquals(2, leaf.children.orEmpty().size)
        for (fn in entries) {
            assertSame(fn.kind, ShaderNodeTypes.of(fn.kind.id))
            compile(call(fn.kind.id))
        }
    }

    @Test
    fun `two calls of a graph function use distinct argument bindings in vertex and fragment shaders`() {
        val path = "hollowengine:shaders/graph/pulse.shadergraph"
        val source = requireNotNull(javaClass.getResource("/assets/hollowengine/shaders/graph/pulse.shadergraph")).readText()
        save(path, source)
        val pulse = readFunctionGraph(source)
        val preview = ShaderGraphCompiler.compilePreview(pulse)
        assertTrue("return" in preview.previewIndex)
        assertContains(ShaderGraphTemplates.preview(preview), "sin(")
        val graph = call(path).withPinExpression("n", "speed", "3.0")
            .withNode(ShaderGraphNode("other", path, values = mapOf("speed" to listOf(4f))))
            .withLink("other", "Out", "out", SurfaceOutputs.EMISSION)
            .withLink("n", "Out", "out", SurfaceOutputs.VERTEX_OFFSET)
        val code = compile(graph)
        assertTrue(ShaderInput.TIME in code.inputs)
        assertTrue(code.properties.isEmpty())
        assertContains(ShaderGraphTemplates.surface(code, ShaderGraphTemplates.MESH).vertex, "sin(")
    }

    @Test
    fun `export cannot borrow a function from the editor or load a file from the classpath`(@TempDir root: File) {
        save(file, "float fade(float x) { return x; }")
        val id = ShaderMaterials.functions.values.single { it.location == file }.kind.id
        val disk = root.resolve("function.material")
        fun exportFailure(graph: ShaderGraph): String {
            disk.writeText(ShaderGraphFormat.write(graph))
            val error = assertFailsWith<IllegalArgumentException> {
                ShaderMaterials.bakeAssets(sequenceOf("assets/test/materials/function.material" to disk))
            }
            return error.message.orEmpty()
        }
        assertContains(exportFailure(call(id)), "UNKNOWN_NODE")
        assertNotNull(ShaderNodeTypes.of(id))
        val graph = call(ShaderNodeLibrary.SLANG_FILE).withOption("n", "file", "test:shaders/pins.slang")
            .withOption("n", "function", "tint")
        assertNotNull(graph.node("n")?.slangFile)
        assertContains(exportFailure(graph), "Missing Slang resource in export")
        assertNotNull(graph.node("n")?.slangFile)
    }

    @Test
    fun `editor and export enforce the same UTF-8 byte limit`(@TempDir root: File) {
        val disk = root.resolve("fade.slang")
        val files = sequenceOf("assets/test/shaders/effects/fade.slang" to disk)
        val valid = "float fade(float x) { return x; } //".padEnd(256 * 1024 - 2) + "я"
        disk.writeText(valid)
        save(file, valid)
        assertTrue(ShaderMaterials.functions.values.any { it.location == file })
        assertTrue(ShaderMaterials.bakeAssets(files).isEmpty())
        disk.appendText("!")
        save(file, "$valid!")
        assertFalse(ShaderMaterials.functions.values.any { it.location == file })
        val error = assertFailsWith<IllegalArgumentException> { ShaderMaterials.bakeAssets(files) }
        assertContains(error.message.orEmpty(), "256 KiB")

        val functionFile = root.resolve("glow.shadergraph")
        val graphFiles = sequenceOf("assets/test/shaders/effects/glow.shadergraph" to functionFile)
        for (invalid in listOf(" ".repeat(256 * 1024 + 1).encodeToByteArray(), byteArrayOf(0xFF.toByte()))) {
            functionFile.writeBytes(invalid)
            val document = HollowIdeShaderGraphDocument(invalid, function = true)
            assertNotNull(document.error)
            assertContentEquals(invalid, document.encode())
            assertFailsWith<IllegalArgumentException> { ShaderMaterials.bakeAssets(graphFiles) }
        }
    }

    @Test
    fun `nested graph samples use the root target in materials and previews`() {
        fun body(type: String, pin: String) = defaultFunctionGraph()
            .withOption("return", "result", "float3")
            .withNode(ShaderGraphNode("f", type))
            .withLink("f", pin, "return", RETURN_PIN)
        save(function, ShaderGraphFormat.write(body("hollowengine:texture/sample", "RGB")))
        val wrapper = "test:shaders/wrapper.shadergraph"
        save(wrapper, ShaderGraphFormat.write(body(function, "Out")))
        val post = ShaderNodeLibrary.defaultPost().withNode(ShaderGraphNode("f", wrapper))
            .withLink("f", "Out", "output", PostOutputs.COLOR)
        val code = ShaderGraphCompiler.compile(post)
        assertEquals(emptyList(), code.diagnostics)
        assertContains(code.fragment.text, "sg_source(sg_texture_uv)")
        assertContains(ShaderGraphCompiler.compilePreview(post).statements.text, "sg_source(sg_texture_uv)")
        assertContains(ShaderGraphCompiler.compile(call(wrapper)).fragment.text, "Sampler0.Sample(sg_texture_uv)")
    }

    @Test
    fun `saving a Slang dependency rebuilds all transitive callers`() {
        save(file, "float fade(float x) { return x; }")
        val id = ShaderMaterials.functions.values.single { it.location == file }.kind.id
        val body = defaultFunctionGraph().withNode(ShaderGraphNode("f", id))
            .withPinExpression("f", "x", "value * value")
            .withLink("f", "Out", "return", RETURN_PIN)
        save(function, ShaderGraphFormat.write(body))
        val wrapper = "test:shaders/wrapper.shadergraph"
        save(wrapper, ShaderGraphFormat.write(defaultFunctionGraph().withNode(ShaderGraphNode("f", function))
            .withLink("argument", "Out", "f", "value").withLink("f", "Out", "return", RETURN_PIN)))
        val graph = call(wrapper).withPinExpression("n", "value", "time")
        compile(graph)
        ShaderMaterials.changed(material, graph)
        val old = assertNotNull(ShaderMaterials.code(material))
        assertContains(save(file, "float fade(float x) { return sin(x); }"), material)
        val fresh = assertNotNull(ShaderMaterials.code(material))
        assertNotSame(old, fresh)
        assertContains(ShaderGraphTemplates.surface(fresh, ShaderGraphTemplates.MESH).fragment, "sin(")
        assertContains(ShaderMaterials.slangChanged(file, removed = true), material)
        assertTrue(assertNotNull(ShaderMaterials.code(material)).diagnostics.isNotEmpty())
    }

    @Test
    fun `function documents open with typed return and recursion reports the caller`() {
        val doc = HollowIdeShaderGraphDocument(byteArrayOf(), function = true)
        assertEquals(defaultFunctionGraph(), doc.graph)
        doc.edit { it.withOption("return", "result", "float3").withNode(ShaderGraphNode("recurse", function))
            .withLink("recurse", "Out", "return", RETURN_PIN) }
        save(function, doc.encode().decodeToString())
        val code = ShaderGraphCompiler.compile(call(function))
        assertTrue(code.diagnostics.any { it.node == "n" && it.problem == ShaderProblem.CYCLE })
        assertEquals(ShaderType.VEC3, code.types.output("n", "Out"))
        assertFailsWith<IllegalArgumentException> { readFunctionGraph(ShaderGraphFormat.write(ShaderNodeLibrary.defaultSurface())) }
        assertTrue(HollowIdeShaderGraphDocument(doc.encode()).readOnly)
    }
}
