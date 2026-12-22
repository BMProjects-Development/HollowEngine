package ru.hollowhorizon.hollowengine.client.shadergraph

import androidx.compose.runtime.CompositionLocalProvider
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.graph.*
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDrag
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeEditorSession
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiCodeEditor
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiCodeInsight
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeShaderGraphDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.style.compileHss
import kotlin.test.*

class SlangNodeUiTest {
    private val node = ShaderGraphNode("n", ShaderNodeLibrary.SLANG_INLINE, preview = false)
    private val document = HollowIdeShaderGraphDocument(ShaderGraphFormat.write(ShaderGraph(nodes = listOf(node))).encodeToByteArray())
    private val controller = GraphEditorController(ShaderGraphCanvasId, GraphEditorState())
    private val drag = UiDragAndDropState()
    private var time = 0L

    private fun surface(): HollowUiSurface {
        fun css(name: String) = requireNotNull(javaClass.getResource("/assets/hollowengine/ui/styles/$name.hss")).readText()
        val surface = HollowUiSurface(stylesheet = compileHss(css("theme") + "\n" + css("graph-nodes")))
        val actions = GraphNodeActions(document, controller)
        val previews = ShaderGraphPreviews()
        surface.setContent {
            val graph = document.graph
            val code = ShaderGraphCompiler.compile(graph)
            val boxes = graph.nodes.associate { n ->
                n.id to ShaderNodeLayout.of(graph, n, requireNotNull(ShaderNodeTypes.of(n.type)), code.types)
            }
            val model = ShaderGraphEditorModel(document, code, ShaderGraphScene.of(graph, boxes), controller::select)
            controller.model = model
            CompositionLocalProvider(LocalDragAndDrop provides drag) {
                GraphEditorCanvas(controller, Modifier.size(900.px, 800.px).slangDrop(document, controller)) {
                    ShaderGraphSceneView(graph, model, controller, code.types, emptyMap(), previews, actions)
                }
            }
        }
        return surface
    }

    private fun HollowUiSurface.pump(): HollowUiFrame {
        repeat(2) { frame(900f, 800f, -1f, -1f, time.also { time += 16_000_000L }) }
        return frame(900f, 800f, -1f, -1f, time.also { time += 16_000_000L })
    }

    private fun HollowUiSurface.click(id: String) {
        val frame = pump()
        val rect = frame.layout[assertNotNull(frame.nodeByIdentifier(id), id)].rect
        val x = controller.view.toCanvasX(rect.x + rect.width / 2)
        val y = controller.view.toCanvasY(rect.y + rect.height / 2)
        assertTrue(runtime.mouseClicked(x, y, 0), "$id $rect")
        runtime.mouseReleased(x, y, 0)
    }

    @Test
    fun `plus adds an editable pin and deleting it restores the inputs`() = surface().use { ui ->
        assertNull(ui.pump().nodeByIdentifier("gn-option-n-parameters"))
        ui.click("gn-add-n-false")
        val menu = assertNotNull(controller.menu)
        controller.menu = null
        menu.items.single { it.label == "float2" }.onClick()
        ui.click("gn-port-n-false-value1")
        ui.runtime.keyPressed(GLFW.GLFW_KEY_A, 0, GLFW.GLFW_MOD_CONTROL)
        for (c in "scale") ui.runtime.charTyped(c, 0)
        ui.pump()
        ui.runtime.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0)
        ui.pump()
        val pins = requireNotNull(document.graph.node("n")?.inlineSignature()).inputs
        assertEquals(SlangPin(ShaderType.VEC2, "scale"), pins.last())
        ui.click("gn-port-n-false-scale-remove")
        assertEquals(node.inlineSignature(), document.graph.node("n")?.inlineSignature())
    }

    @Test
    fun `input and output actions follow their pins and add to their own list`() = surface().use { ui ->
        fun y(id: String): Float {
            val frame = ui.pump()
            return frame.layout[assertNotNull(frame.nodeByIdentifier(id), id)].rect.y
        }
        fun choose(output: Boolean, label: String) {
            ui.click("gn-add-n-$output")
            val menu = assertNotNull(controller.menu)
            controller.menu = null
            if (output) assertFalse(menu.items.any { it.label == "Sampler2D" })
            else {
                assertFalse(menu.items.single { it.label == "uv" }.enabled)
                assertFalse(menu.items.any { it.label == "node" || it.label == "resolution" })
            }
            menu.items.single { it.label == label && it.enabled }.onClick()
        }
        choose(false, "normal")
        val signature = assertNotNull(document.graph.node("n")?.inlineSignature())
        assertEquals(ShaderInput.NORMAL, signature.inputs.last().input().fallback)
        assertTrue(y("gn-port-n-false-normal") < y("gn-add-n-false"))
        assertTrue(y("gn-add-n-false") < y("gn-option-n-body"))
        choose(true, "float3")
        assertTrue(y("gn-option-n-body") < y("gn-port-n-true-Out"))
        assertTrue(y("gn-port-n-true-result1") < y("gn-add-n-true"))
        assertEquals("result1 = 0.0;\n$SLANG_BODY", document.graph.node("n")?.options?.get("body"))
        ui.click("gn-port-n-true-result1-remove")
        assertEquals(SLANG_BODY, document.graph.node("n")?.options?.get("body"))
    }

    @Test
    fun `file shortcut opens immediately for an unknown word and accepts a parameter`() {
        val session = HollowIdeEditorSession("assets/test/shaders/demo.slang") {}
        try {
            HollowUiSurface().use { ui ->
                var source = "float shift(float time) { return zzzz"
                ui.setContent {
                    UiCodeEditor(value = source, onChange = { source = it }, id = "slang-file",
                        insight = UiCodeInsight(completions = session.completions))
                }
                ui.click("slang-file")
                ui.runtime.keyPressed(GLFW.GLFW_KEY_END, 0, GLFW.GLFW_MOD_CONTROL)
                ui.runtime.keyPressed(GLFW.GLFW_KEY_SPACE, 57, GLFW.GLFW_MOD_CONTROL)
                assertNotNull(ui.pump().nodeByIdentifier("editable-text-field-completion"))
                ui.runtime.keyPressed(GLFW.GLFW_KEY_TAB, 0, 0)
                ui.pump()
                assertTrue(source.endsWith("return time"), source)
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun `explicit completion replaces an unknown prefix in the inline field`() = surface().use { ui ->
        ui.click("gn-option-n-body")
        ui.runtime.keyPressed(GLFW.GLFW_KEY_A, 0, GLFW.GLFW_MOD_CONTROL)
        for (c in "return zzzz") ui.runtime.charTyped(c, 0)
        assertNull(ui.pump().nodeByIdentifier("editable-text-field-completion"))
        ui.runtime.keyPressed(GLFW.GLFW_KEY_SPACE, 57, GLFW.GLFW_MOD_CONTROL)
        ui.runtime.charTyped(' ', GLFW.GLFW_MOD_CONTROL)
        assertNotNull(ui.pump().nodeByIdentifier("editable-text-field-completion"))
        ui.runtime.keyPressed(GLFW.GLFW_KEY_TAB, 0, 0)
        ui.pump()
        assertFalse(document.graph.node("n")!!.options.getValue("body").contains("zzzz"))
    }

    @Test
    fun `ctrl space keeps suggestions open when GLFW also delivers a space character`() = surface().use { ui ->
        ui.click("gn-option-n-body")
        ui.runtime.keyPressed(GLFW.GLFW_KEY_A, 0, GLFW.GLFW_MOD_CONTROL)
        for (c in "return ") ui.runtime.charTyped(c, 0)
        ui.pump()
        assertTrue(ui.runtime.keyPressed(GLFW.GLFW_KEY_SPACE, 57, GLFW.GLFW_MOD_CONTROL))
        assertNotNull(ui.pump().nodeByIdentifier("editable-text-field-completion"))
        ui.runtime.charTyped(' ', GLFW.GLFW_MOD_CONTROL)
        ui.pump()
        assertEquals("return ", document.graph.node("n")!!.options.getValue("body"))
        assertNotNull(ui.pump().nodeByIdentifier("editable-text-field-completion"))
        ui.runtime.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0)
        ui.runtime.charTyped(' ', 0)
        ui.pump()
        assertEquals("return  ", document.graph.node("n")!!.options.getValue("body"))
    }

    @Test
    fun `typing and accepting a completion edits the actual node body`() = surface().use { ui ->
        ui.click("gn-option-n-body")
        ui.runtime.keyPressed(GLFW.GLFW_KEY_A, 0, GLFW.GLFW_MOD_CONTROL)
        for (c in "return float3(uv, sat") ui.runtime.charTyped(c, 0)
        assertNotNull(ui.pump().nodeByIdentifier("editable-text-field-completion"))
        ui.runtime.keyPressed(GLFW.GLFW_KEY_TAB, 0, 0)
        ui.pump()
        for (c in "tim") ui.runtime.charTyped(c, 0)
        ui.pump()
        ui.runtime.keyPressed(GLFW.GLFW_KEY_TAB, 0, 0)
        ui.pump()
        assertContains(document.graph.node("n")!!.options.getValue("body"), "saturate(time)")
    }

    @Test
    fun `fx edits ordinary inputs with Slang completion and returns to their numbers`() {
        document.edit { ShaderGraph(nodes = listOf(ShaderGraphNode("n", "hollowengine:math/multiply"))) }
        surface().use { ui ->
            ui.click("gn-mode-n-A")
            ui.click("gn-expr-n-A")
            ui.runtime.keyPressed(GLFW.GLFW_KEY_A, 0, GLFW.GLFW_MOD_CONTROL)
            for (c in "sin(tim") ui.runtime.charTyped(c, 0)
            ui.pump()
            ui.runtime.keyPressed(GLFW.GLFW_KEY_SPACE, 57, GLFW.GLFW_MOD_CONTROL)
            assertNotNull(ui.pump().nodeByIdentifier("editable-text-field-completion"))
            ui.runtime.keyPressed(GLFW.GLFW_KEY_TAB, 0, 0)
            ui.pump()
            assertContains(document.graph.node("n")!!.pinExpression("A").orEmpty(), "sin(time")
            ui.click("gn-expr-type-n-A")
            val menu = assertNotNull(controller.menu)
            controller.menu = null
            menu.items.single { it.label == "float3" }.onClick()
            assertEquals("float3", document.graph.node("n")!!.options["exprType.A"])
            ui.click("gn-mode-n-A")
            assertNull(document.graph.node("n")!!.pinExpression("A"))
            assertNotNull(ui.pump().nodeByIdentifier("gn-field-n-A-0"))
        }
    }

    @Test
    fun `shadergraph drop creates a callable block and inline presets accept expressions`() {
        val path = "test:shaders/glow.shadergraph"
        ShaderMaterials.slangChanged(path, ShaderGraphFormat.write(defaultFunctionGraph()))
        try {
            surface().use { ui ->
                ui.click("gn-mode-n-uv")
                assertEquals("uv", document.graph.node("n")?.pinExpression("uv"))
                assertNotNull(ui.pump().nodeByIdentifier("gn-expr-n-uv"))
                drag.begin(UiDragItem(HollowIdeFileDrag("assets/test/shaders/glow.shadergraph")), 520f, 140f)
                assertTrue(drag.drop())
                val call = document.graph.nodes.last()
                assertEquals(path, call.type)
                assertNotNull(ui.pump().nodeByIdentifier("gn-mode-${call.id}-value"))
            }
        } finally {
            ShaderMaterials.slangChanged(path, removed = true)
        }
    }

    @Test
    fun `project drag to composed graph creates file block and opens picker`() = surface().use { ui ->
        ui.pump()
        drag.begin(UiDragItem(HollowIdeFileDrag("assets/test/shaders/pins.slang")), 520f, 140f)
        assertTrue(drag.canDrop)
        assertTrue(drag.drop())
        assertEquals(3, controller.menu?.items?.size)
        controller.menu = null
        val file = document.graph.nodes.last()
        val frame = ui.pump()
        assertNotNull(frame.nodeByIdentifier("gn-option-${file.id}-function"))
        assertNull(frame.nodeByIdentifier("gn-add-${file.id}-true"))
        assertNull(frame.nodeByIdentifier("gn-add-${file.id}-false"))
        assertNotNull(frame.nodeByIdentifier("gn-port-${file.id}-false-state-0"))
        assertNull(frame.nodeByIdentifier("gn-option-${file.id}-parameters"))
        assertNull(frame.nodeByIdentifier("gn-option-${file.id}-result"))
    }
}
