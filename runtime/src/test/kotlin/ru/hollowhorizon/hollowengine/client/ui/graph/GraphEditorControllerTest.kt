package ru.hollowhorizon.hollowengine.client.ui.graph

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.BoxNode
import ru.hollowhorizon.hollowengine.client.ui.UiEvent
import ru.hollowhorizon.hollowengine.client.ui.UiEventKind
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeShaderGraphDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph.ShaderGraphEditorModel
import ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph.ShaderGraphScene
import ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph.ShaderNodeLayout
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiKeyInput
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The controller over a material graph, the way the editor drives it. */
class GraphEditorControllerTest {
    @Test
    fun `only bundles keep ribbon links on both sides of a reroute and during a drag`() {
        val original = ShaderNodeLibrary.defaultSurface()
        val graph = original.withReroute(original.links.first(), "turn", -330f, 0f)
        val model = Fixture(graph).controller.model
        val links = model.scene.links
        assertEquals(original.links.size + 1, links.size)
        for (link in links) {
            val bundle = link.from.node == "base" || link.from.node == "turn"
            val style = if (bundle) GraphLinkStyle.RIBBON else GraphLinkStyle.WIRE
            assertEquals(style, link.style)
            assertEquals(style, model.linkStyle(link.from))
            assertEquals(style, model.linkStyle(link.to))
        }
    }

    @Test
    fun `resizing a fitted canvas follows the graph until the user moves the view`() {
        val view = GraphViewState()
        val bounds = GraphRect(-500f, -250f, 1000f, 500f)
        val items = listOf(GraphMiniMapItem(bounds, GraphLinkColor))
        view.frame(bounds, 354f, 127f, onResize = true)
        val small = view.zoom
        assertFalse(view.needsMinimap(items, 354f, 127f))
        view.frame(bounds, 850f, 625f, onResize = true)
        assertTrue(view.zoom > small)
        assertFalse(view.needsMinimap(items, 850f, 625f))
        view.panBy(400f, 0f)
        assertTrue(view.needsMinimap(items, 850f, 625f))
        val moved = view.panX
        view.frame(bounds, 1400f, 800f, onResize = true)
        assertEquals(moved, view.panX)
        view.frame(bounds, 1400f, 800f)
        assertFalse(view.needsMinimap(items, 1400f, 800f))
        assertEquals(700f, view.toCanvasX(bounds.centerX))
    }

    @Test
    fun `resource graphs support selection without modifying nodes or history`() {
        val fixture = Fixture(ShaderGraph(nodes = nodes), locked = true)
        val before = fixture.document.graph
        val node = GraphSelection.of("a")
        fixture.controller.select(node)
        fixture.controller.duplicateSelection()
        fixture.controller.deleteSelection()
        fixture.document.edit { it.copy(nodes = emptyList()) }
        assertEquals(node, fixture.controller.selection)
        assertEquals(before, fixture.document.graph)
        assertFalse(fixture.document.isModified)
        assertFalse(fixture.document.history.undo())
    }

    @Test
    fun `grab can be confirmed as a single undoable move`() {
        val fixture = Fixture(ShaderGraph(nodes = nodes))
        fixture.controller.select(GraphSelection.of("a"))
        fixture.controller.updatePointer(GraphPointer(100f, 100f, 100f, 100f, 40f, 40f))
        fixture.controller.handleKey(key(GLFW.GLFW_KEY_G))
        fixture.controller.updatePointer(GraphPointer(150f, 120f, 150f, 120f, 90f, 60f))
        fixture.controller.endMove(true)
        assertEquals(50f, fixture.document.graph.node("a")?.x)
        assertTrue(fixture.document.history.undo())
        assertEquals(0f, fixture.document.graph.node("a")?.x)
    }
    @Test
    fun `grab follows the pointer and escape restores the node`() {
        val fixture = Fixture(ShaderGraph(nodes = nodes))
        fixture.controller.select(GraphSelection.of("a"))
        fixture.controller.updatePointer(GraphPointer(100f, 100f, 100f, 100f, 40f, 40f))
        assertTrue(fixture.controller.handleKey(key(GLFW.GLFW_KEY_G)))
        fixture.controller.updatePointer(GraphPointer(150f, 120f, 150f, 120f, 90f, 60f))
        assertEquals(50f, fixture.document.graph.node("a")?.x)
        assertTrue(fixture.controller.handleKey(key(GLFW.GLFW_KEY_ESCAPE)))
        assertEquals(0f, fixture.document.graph.node("a")?.x)
        assertFalse(fixture.controller.moving)
    }
    private val nodes = listOf(
        ShaderGraphNode("a", "hollowengine:math/add"),
        ShaderGraphNode("b", "hollowengine:math/add", x = 300f),
        ShaderGraphNode("c", "hollowengine:math/add", x = 600f),
        ShaderGraphNode("out", ShaderNodeLibrary.MATERIAL_OUTPUT, x = 900f),
    )

    @ParameterizedTest
    @ValueSource(ints = [GLFW.GLFW_MOD_CONTROL, GLFW.GLFW_MOD_SHIFT])
    fun `deselecting the last node closes the gesture and keeps undo usable`(modifiers: Int) {
        val fixture = Fixture(ShaderGraph(nodes = nodes))
        fixture.document.edit { it.withNodeAt("b", 320f, 20f) }
        fixture.refresh()
        fixture.controller.select(GraphSelection.of("a"))

        fixture.controller.pressNode("a", GraphNodeGesture(0f, 0f, 0f, 0f, modifiers))
        fixture.controller.releaseNode()

        assertTrue(fixture.controller.selection.nodes.isEmpty())
        assertTrue(fixture.document.history.undo(), "A selection-only press must not leave an open undo transaction")
        assertEquals(300f, fixture.document.graph.node("b")?.x)
    }

    @Test
    fun `select all includes nodes hidden in collapsed groups`() {
        val fixture = Fixture(
            ShaderGraph(
                nodes = nodes,
                groups = listOf(ShaderGraphGroup("group", "Group", listOf("a", "b"), collapsed = true)),
            )
        )

        assertTrue(fixture.controller.handleKey(key(GLFW.GLFW_KEY_A, GLFW.GLFW_MOD_CONTROL)))

        assertEquals(nodes.map { it.id }.toSet(), fixture.controller.selection.nodes)
    }

    @Test
    fun `rewiring the last collapsed output keeps the exact destination pin`() {
        val link = ShaderGraphLink("a", "Out", "b", "A")
        val group = ShaderGraphGroup("group", "Group", listOf("a"), collapsed = true)
        val fixture = Fixture(ShaderGraph(nodes = nodes, groups = listOf(group), links = listOf(link)))
        val editor = fixture.controller
        fun input(name: String) = editor.model.scene.pins.single { it.node == "b" && it.name == name && !it.output }
        editor.pressPin(input("A"), 0f, 0f)
        fixture.refresh()
        assertTrue(editor.model.scene.pins.none { it.node == "a" })
        val target = input("B")
        editor.dragPin(editor.view.toCanvasX(target.x), editor.view.toCanvasY(target.y), 0f, 0f)
        editor.finishLink()
        assertEquals(listOf(link.copy(input = "B")), fixture.document.graph.links)
    }

    @Test
    fun `escape while rewiring restores the detached link`() {
        val original = ShaderGraphLink("a", "Out", "b", "A")
        val fixture = Fixture(ShaderGraph(nodes = nodes, links = listOf(original)))
        val input = fixture.controller.model.scene.pins.first { it.node == "b" && it.name == "A" && !it.output }
        fixture.controller.pressPin(input, 0f, 0f)
        assertTrue(fixture.document.graph.links.isEmpty(), "The test must actually pick up the existing wire")
        fixture.refresh()

        assertTrue(fixture.controller.handleKey(key(GLFW.GLFW_KEY_ESCAPE)))

        assertEquals(
            listOf(original),
            fixture.document.graph.links,
            "Escape should cancel the rewire, including its eager detach"
        )
        assertFalse(fixture.document.history.canUndo, "A cancelled gesture should not become an edit")
    }

    @Test
    fun `creating a reroute from the link menu is one undo step`() {
        val fixture = Fixture(ShaderGraph(nodes = nodes))
        val pending = GraphPendingLink(GraphPin("a", "Out", true, 0f, 0f), 400f, 400f, 400f, 400f)
        val items = fixture.controller.model.offerNodes(pending, 400f, 400f)

        items.first().onClick()
        assertEquals(1, fixture.document.graph.links.size)
        assertEquals(nodes.size + 1, fixture.document.graph.nodes.size)
        assertTrue(fixture.document.history.undo())

        assertEquals(
            nodes, fixture.document.graph.nodes, "Undo must remove the newly created node together with its wire"
        )
        assertTrue(fixture.document.graph.links.isEmpty())
    }

    @Test
    fun `undoing another wire removal keeps the selected wire identity`() {
        val first = ShaderGraphLink("a", "Out", "b", "A")
        val selected = ShaderGraphLink("a", "Out", "c", "A")
        val last = ShaderGraphLink("b", "Out", "c", "B")
        val fixture = Fixture(ShaderGraph(nodes = nodes, links = listOf(first, selected, last)))
        fixture.document.edit { it.withoutLink(first) }
        fixture.refresh()
        fixture.controller.select(GraphSelection.ofLink(fixture.controller.model.scene.links.first().key))

        assertTrue(fixture.document.history.undo())
        fixture.refresh()
        fixture.controller.deleteSelection()

        assertEquals(
            listOf(first, last), fixture.document.graph.links, "Delete must still act on the wire selected before undo"
        )
    }

    @Test
    fun `ordinary node selection closes its gesture and keeps undo usable`() {
        val fixture = Fixture(ShaderGraph(nodes = nodes))
        fixture.document.edit { it.withNodeAt("b", 320f, 20f) }
        fixture.refresh()

        fixture.controller.pressNode("a", GraphNodeGesture(0f, 0f, 0f, 0f, 0))
        fixture.controller.releaseNode()

        assertTrue(fixture.document.history.undo())
        assertEquals(300f, fixture.document.graph.node("b")?.x)
    }

    private fun key(code: Int, modifiers: Int = 0) = UiKeyInput(
        UiEvent(UiEventKind.KEY_PRESSED, BoxNode(), key = code, modifiers = modifiers),
    )

    private class Fixture(graph: ShaderGraph, locked: Boolean = false) {
        val document = HollowIdeShaderGraphDocument("test${graph.target.extension}", ShaderGraphFormat.write(graph).toByteArray(), locked)
        val controller = GraphEditorController("test-graph", GraphEditorState())

        init {
            refresh()
        }

        fun refresh() {
            val graph = document.graph
            val code = ShaderGraphCompiler.compile(graph)
            val boxes = graph.nodes.associate { node ->
                node.id to ShaderNodeLayout.of(graph, node, checkNotNull(ShaderNodeTypes.of(node)), code.types)
            }
            controller.model =
                ShaderGraphEditorModel(document, code, ShaderGraphScene.of(graph, boxes), controller::select)
        }
    }
}
