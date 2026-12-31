package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeShaderGraphDocument
import kotlin.test.*

class ShaderGraphInterfaceEditsTest {
    @Test
    fun `a local value can replace an inherited field and return to it without changing the links`() {
        val source = ShaderNodeLibrary.defaultPbr()
        val shading = source.nodes.single { it.type == ShaderNodeLibrary.PRINCIPLED }
        fun rows(graph: ShaderGraph): List<ShaderNodeRow> {
            val node = graph.node(shading.id)!!
            val type = ShaderNodeTypes.of(node)!!
            return ShaderNodeLayout.of(graph, node, type, ShaderGraphCompiler.compile(graph).types).rows
        }
        val inherited = rows(source).filterIsInstance<ShaderNodeRow.Input>().single { it.pin.name == "Roughness" }
        assertTrue(inherited.inherited)
        val changed = source.withOverride(shading.id, inherited.pin, true)
        val value = rows(changed).filterIsInstance<ShaderNodeRow.Value>().single { it.pin.name == "Roughness" }
        assertTrue(value.reset)
        assertFalse(ShaderInput.BASE_ROUGHNESS in ShaderGraphCompiler.compile(changed).inputs)
        assertEquals(source, changed.withOverride(shading.id, value.pin, false))
    }

    @Test
    fun `a locked function keeps its actual ports and omits the extension targets`() {
        val graph = ShaderNodeLibrary.default(ShaderTarget.FUNCTION)
        val node = graph.nodes.first().newSocket("Amount", ShaderType.FLOAT)
        val kind = ShaderNodeTypes.of(node)!!
        val types = ShaderGraphCompiler.compile(graph.replaceSockets(node)).types
        val locked = ShaderNodeLayout.of(graph, node, kind, types, editable = false)
        val editor = ShaderNodeLayout.of(graph, node, kind, types, editable = true)
        assertEquals(listOf("Amount"), locked.pins.map { it.name })
        assertEquals(listOf("Amount", ExtendPin), editor.pins.map { it.name })
    }

    @Test
    fun `dragging onto the spare socket infers nested fields and one undo removes both pin and link`() {
        val graph = ShaderNodeLibrary.defaultPbr()
            .withNode(ShaderGraphNode("combine", ShaderNodeLibrary.COMBINE_BUNDLE))
            .withNode(ShaderGraphNode("separate", ShaderNodeLibrary.SEPARATE_BUNDLE))
        val document = HollowIdeShaderGraphDocument("test.material", ShaderGraphFormat.write(graph).encodeToByteArray())
        val source = graph.nodes.single { it.type == ShaderNodeLibrary.BASE_SURFACE }.id
        val initialTypes = ShaderGraphCompiler.compile(graph).types
        document.edit { it.connectPins(source, "Surface", "combine", ExtendPin, initialTypes) }
        val nested = document.graph.node("combine")!!.fields.single()
        assertEquals(ShaderType.BUNDLE, nested.type)
        assertTrue(nested.fields.any { it.name == "Roughness" })
        val nextTypes = ShaderGraphCompiler.compile(document.graph).types
        document.edit { it.connectPins("combine", "Bundle", "separate", "Bundle", nextTypes) }
        assertEquals(listOf(nested), document.graph.node("separate")!!.fields)
        assertTrue(document.history.undo())
        assertNull(document.graph.linkInto("separate", "Bundle"))
        assertTrue(document.graph.node("separate")!!.fields.isEmpty())
        assertTrue(document.history.undo())
        assertEquals(graph, document.graph)
    }

    @Test
    fun `a field rename keeps its routes and deleting the field disconnects only that side`() {
        val graph = ShaderNodeLibrary.default(ShaderTarget.FUNCTION)
        val input = graph.nodes.first { it.type == ShaderNodeLibrary.FUNCTION_INPUT }.newSocket("Amount", ShaderType.FLOAT)
        val output = graph.nodes.first { it.type == ShaderNodeLibrary.FUNCTION_OUTPUT }.newSocket("Out", ShaderType.FLOAT)
        val bundle = ShaderGraphNode("make", ShaderNodeLibrary.COMBINE_BUNDLE).newSocket("Bundle", ShaderType.FLOAT)
        val split = ShaderGraphNode("split", ShaderNodeLibrary.SEPARATE_BUNDLE).newSocket("X", ShaderType.FLOAT)
        val wired = graph.replaceSockets(input).replaceSockets(output).withNode(bundle).withNode(split)
            .withLink(input.id, "Amount", bundle.id, "Bundle").withLink(bundle.id, "Bundle", split.id, "Bundle")
            .withLink(split.id, "X", output.id, "Out")
        val renamed = wired.replaceSocket(bundle, 0, ShaderSocket("X", ShaderType.FLOAT))
        assertEquals(input.id, renamed.linkInto(bundle.id, "X")?.from)
        assertEquals("Bundle", renamed.linkInto(split.id, "Bundle")?.output)
        assertTrue(ShaderGraphCompiler.compile(renamed).diagnostics.isEmpty())
        val unlinked = renamed.replaceSockets(bundle.copy(fields = emptyList()))
        assertEquals(2, unlinked.links.size)
        assertNull(unlinked.linkInto(bundle.id, "X"))
        assertEquals(bundle.id, unlinked.linkInto(split.id, "Bundle")?.from)
    }

    @Test
    fun `changing an input type drops its stale override while a rename preserves the value`() {
        val make = ShaderGraphNode("make", ShaderNodeLibrary.COMBINE_BUNDLE).newSocket("Amount", ShaderType.FLOAT)
        val graph = ShaderGraph(nodes = listOf(make)).withValue("make", "Amount", listOf(0.5f))
        val renamed = graph.replaceSocket(make, 0, ShaderSocket("Opacity", ShaderType.FLOAT))
        assertEquals(mapOf("Opacity" to listOf(0.5f)), renamed.node("make")!!.values)
        val changed = renamed.replaceSocket(renamed.node("make")!!, 0, ShaderSocket("Opacity", ShaderType.TEXTURE))
        assertTrue(changed.node("make")!!.values.isEmpty())
    }

    @Test
    fun `dropping a texture sample onto an alpha input chooses its scalar channel`() {
        val sample = ShaderGraphNode("sample", "hollowengine:texture/sample")
        assertEquals("A", sample.outputFor(ShaderPinType.FLOAT))
        assertEquals("RGB", sample.outputFor(ShaderPinType.VEC3))
    }

    @Test
    fun `extracting connected nodes preserves fan-out and rejects a cut that would create a call cycle`() {
        val graph = ShaderGraph(
            nodes = listOf(
                ShaderGraphNode("a", "hollowengine:math/add"),
                ShaderGraphNode("b", "hollowengine:math/add"),
                ShaderGraphNode("c", "hollowengine:math/add"),
                ShaderGraphNode("out", ShaderNodeLibrary.SURFACE_OUTPUT),
            ),
            links = listOf(
                ShaderGraphLink("a", "Out", "b", "A"), ShaderGraphLink("a", "Out", "b", "B"),
                ShaderGraphLink("b", "Out", "c", "A"), ShaderGraphLink("b", "Out", "c", "B"),
                ShaderGraphLink("c", "Out", "out", SurfaceOutputs.ALPHA),
            ),
        )
        val original = ShaderGraphCompiler.compile(graph)
        val extracted = assertNotNull(graph.extractFunction(setOf("b"), original.types))
        val path = "test:materials/sum.shaderfunc"
        val caller = extracted.replace(path)
        val call = caller.nodes.single { it.type == ShaderNodeLibrary.FUNCTION_CALL }
        assertEquals(1, call.fields.size)
        assertEquals(1, call.results.size)
        assertEquals(2, caller.links.count { it.from == call.id })
        assertEquals(1, caller.links.count { it.to == call.id })
        val restored = ShaderGraphFormat.read(ShaderGraphFormat.write(extracted.function), path)
        val compiled = ShaderGraphCompiler.compile(caller, lookup = { restored.takeIf { _ -> it == path } })
        assertTrue(compiled.diagnostics.isEmpty(), compiled.diagnostics.toString())
        assertEquals(original.outputs.keys, compiled.outputs.keys)
        assertNull(graph.extractFunction(setOf("a", "c"), original.types))
    }
}
