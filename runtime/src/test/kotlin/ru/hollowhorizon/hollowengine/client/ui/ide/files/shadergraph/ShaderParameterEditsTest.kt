package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.graph.GraphPin
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeShaderGraphDocument
import kotlin.test.*

class ShaderParameterEditsTest {
    @Test
    fun `exposure follows the current function default unless the call has an explicit override`() {
        val path = "test:layer.material"
        val input = ShaderGraphProperty("Mask", default = listOf(0.25f))
        val original = ShaderNodeLibrary.defaultPbr().withProperty(input)
        val current = original.withProperty(input.copy(default = listOf(0.75f)))
        val call = ShaderNodeLibrary.call(path, original)
        val outer = ShaderNodeLibrary.defaultPbr().withNode(call)
        val types = ShaderGraphCompiler.compile(outer, lookup = { current }).types
        val inherited = assertNotNull(outer.exposedProperty(call, input.name, types) { current })
        assertEquals(listOf(0.75f), inherited.default)
        val override = call.copy(values = mapOf(input.name to listOf(0.5f)))
        val authored = assertNotNull(outer.exposedProperty(override, input.name, types) { current })
        assertEquals(listOf(0.5f), authored.default)
        assertEquals(listOf(0.25f), call.fields.single().default)
    }

    @Test
    fun `exposing a pin publishes its current value and one undo restores the entire graph`() {
        val source = ShaderNodeLibrary.defaultPbr().withValue("pbr", "IOR", listOf(1.33f))
            .withProperty(ShaderGraphProperty("IOR", default = listOf(1.6f)))
        val document = HollowIdeShaderGraphDocument("test.material", ShaderGraphFormat.write(source).encodeToByteArray())
        val types = ShaderGraphCompiler.compile(source).types
        val node = checkNotNull(source.node("pbr"))
        val property = assertNotNull(source.exposedProperty(node, "IOR", types))
        val pin = GraphPin(node.id, "IOR", false, node.x, node.y)
        document.edit { it.withExposedProperty(pin, property, types, emptyList()) }
        val graph = document.graph
        val code = ShaderGraphCompiler.compile(graph)
        assertTrue(code.diagnostics.isEmpty(), code.diagnostics.toString())
        assertEquals("IOR2", property.name)
        assertEquals(listOf(1.33f), code.properties.single().default)
        assertNull(graph.exposedProperty(node, "IOR", code.types))
        assertTrue(document.history.undo())
        assertEquals(source, document.graph)
        assertTrue(document.history.redo())
        assertEquals(graph, document.graph)
    }

    @Test
    fun `bundle and generated inputs stay live until overridden by an authored value`() {
        val source = ShaderNodeLibrary.defaultPbr()
        val types = ShaderGraphCompiler.compile(source).types
        val node = checkNotNull(source.node("pbr"))
        assertNull(source.exposedProperty(node, "Surface", types))
        assertNull(source.exposedProperty(node, "BaseColor", types))
        val custom = source.withValue("pbr", "BaseColor", listOf(0.25f, 0.35f, 0.45f))
        val color = assertNotNull(custom.exposedProperty(checkNotNull(custom.node("pbr")), "BaseColor", types))
        assertEquals(ShaderType.COLOR, color.type)
        assertEquals(listOf(0.25f, 0.35f, 0.45f, 1f), color.default)
    }
}
