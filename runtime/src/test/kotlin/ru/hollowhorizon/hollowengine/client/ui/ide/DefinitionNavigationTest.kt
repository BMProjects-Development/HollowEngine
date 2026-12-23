package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.gui.scripting.testFileTypes
import ru.hollowhorizon.hollowengine.client.ui.HollowUiSurface
import ru.hollowhorizon.hollowengine.client.ui.Modifier
import ru.hollowhorizon.hollowengine.client.ui.TestFontFamily
import ru.hollowhorizon.hollowengine.client.ui.px
import ru.hollowhorizon.hollowengine.client.ui.size
import ru.hollowhorizon.hollowengine.client.ui.text.UiTextLayouter
import ru.hollowhorizon.hollowengine.client.ui.widgets.TextFieldState
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiCodeEditor
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiCodeInsight
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiInlineStyle
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiTextHighlight
import ru.hollowhorizon.hollowengine.client.ui.widgets.computeEditableFieldLayout
import ru.hollowhorizon.hollowengine.common.scripting.ide.DefinitionLocation
import ru.hollowhorizon.hollowengine.common.scripting.ide.withNormalizedLineSeparators
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DefinitionNavigationTest {
    @Test
    fun `mouse navigation resolves the clicked offset in editable and read only code`() {
        val text = "fun declaration() {}\ndeclaration()"
        val offset = text.lastIndexOf("declaration") + 2
        for (readOnly in listOf(false, true)) {
            val editor = TextFieldState(text, initialCaret = 0, multiline = true, readOnly = readOnly)
            val navigated = mutableListOf<Int>()
            HollowUiSurface().use { surface ->
                surface.setContent {
                    UiCodeEditor(
                        value = text, onChange = {}, state = editor, readOnly = readOnly,
                        insight = UiCodeInsight(
                            highlighter = { listOf(UiTextHighlight(text.lastIndexOf("declaration"), text.length - 2, UiInlineStyle())) },
                            onDefinitionClick = { navigated += it },
                        ),
                        fontFamily = TestFontFamily, fontSize = 10f,
                        id = "navigation-editor",
                        modifier = Modifier.size(300.px, 150.px),
                    )
                }
                var tick = 0L
                fun frames() = repeat(4) { surface.frame(400f, 250f, -1f, -1f, ++tick * 16_000_000L) }
                frames()
                val viewport = editor.scroll.viewport
                val frame = assertNotNull(surface.runtime.lastFrame)
                val gutter = frame.layout[assertNotNull(frame.nodeByIdentifier("navigation-editor-gutter"))].rect
                val x = gutter.x + gutter.width + editor.fontSize * 0.25f +
                    UiTextLayouter.measureTextWidth("de", editor.fontSize, editor.fontFamily) + 1f
                val y = viewport.y + 13f
                fun click(button: Int, modifiers: Int = 0, atX: Float = x) {
                    surface.runtime.mouseClicked(atX, y, button, modifiers)
                    surface.runtime.mouseReleased(atX, y, button, modifiers)
                    frames()
                }
                click(GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_MOD_CONTROL)
                assertEquals(listOf(offset), navigated)
                click(GLFW.GLFW_MOUSE_BUTTON_MIDDLE)
                assertEquals(listOf(offset, offset), navigated)
                click(GLFW.GLFW_MOUSE_BUTTON_LEFT)
                assertEquals(listOf(offset, offset), navigated)
                click(GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_MOD_CONTROL, viewport.x + 250f)
                assertEquals(listOf(offset, offset), navigated)
                surface.runtime.mouseClicked(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_MOD_CONTROL)
                surface.runtime.mouseDragged(x + 25f, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, 25f, 0f, GLFW.GLFW_MOD_CONTROL)
                surface.runtime.mouseReleased(x + 25f, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_MOD_CONTROL)
                assertEquals(listOf(offset, offset), navigated)
                assertEquals(text, editor.text)
            }
        }
    }

    @Test
    fun `navigation before the first editor frame scrolls to the declaration`() {
        val text = (1..100).joinToString("\n") { "fun declaration$it() {}" }
        val editor = TextFieldState(text, multiline = true)
        editor.moveCaret(text.indexOf("declaration80"))
        editor.focus()
        HollowUiSurface().use { surface ->
            surface.setContent {
                UiCodeEditor(value = text, onChange = {}, state = editor,
                    modifier = Modifier.size(300.px, 150.px))
            }
            repeat(6) { tick -> surface.frame(400f, 250f, -1f, -1f, tick * 16_000_000L) }
            assertTrue(editor.scroll.offsetY > 0f, "The editor must reveal the requested declaration")
        }
    }

    @Test
    fun `search hits align with the popup and stop at the actual document bottom`() {
        val text = (1..80).joinToString("\n") { "fun declaration$it() {}" }
        val editor = TextFieldState(text, multiline = true)
        val popupY = 44f
        val middle = text.indexOf("declaration40")
        editor.moveCaretNearTop(middle, popupY)
        editor.focus()
        HollowUiSurface().use { surface ->
            surface.setContent {
                UiCodeEditor(value = text, onChange = {}, state = editor, fontSize = 10f, fontFamily = TestFontFamily,
                    modifier = Modifier.size(300.px, 150.px))
            }
            var tick = 0L
            fun frames() = repeat(8) { surface.frame(400f, 250f, -1f, -1f, ++tick * 16_000_000L) }
            frames()
            val layout = computeEditableFieldLayout(text, editor.fontSize, editor.fontFamily, false, 300f)
            assertEquals(popupY, editor.scroll.viewport.y + layout.caretAt(middle).y - editor.scroll.offsetY, 1f)

            val bottom = text.indexOf("declaration80")
            editor.moveCaretNearTop(bottom, popupY)
            frames()
            assertEquals(layout.documentHeight - editor.scroll.viewport.height, editor.scroll.offsetY, 1f)
            val bottomY = layout.caretAt(bottom).y - editor.scroll.offsetY
            assertTrue(bottomY in 0f..editor.scroll.viewport.height)

            editor.moveCaretNearTop(text.indexOf("declaration1"), popupY)
            frames()
            assertEquals(0f, editor.scroll.offsetY)
        }
    }

    @Test
    fun `repeating navigation reveals a declaration even when the caret is already there`() {
        val text = (1..100).joinToString("\n") { "fun declaration$it() {}" }
        val editor = TextFieldState(text, multiline = true)
        val offset = text.indexOf("declaration80")
        editor.moveCaret(offset)
        HollowUiSurface().use { surface ->
            surface.setContent {
                UiCodeEditor(value = text, onChange = {}, state = editor,
                    modifier = Modifier.size(300.px, 150.px))
            }
            var tick = 0L
            fun frames() = repeat(6) { surface.frame(400f, 250f, -1f, -1f, ++tick * 16_000_000L) }
            frames()
            editor.scroll.scrollTo(y = 0f)
            frames()
            assertEquals(0f, editor.scroll.offsetY)
            editor.moveCaret(offset)
            frames()
            assertTrue(editor.scroll.offsetY > 0f, "A repeated navigation request must reveal the caret")
        }
    }

    @Test
    fun `remounting preserves manual scrolling and follows navigation while the tab was hidden`() {
        val text = (1..100).joinToString("\n") { "fun declaration$it() {}" }
        val editor = TextFieldState(text, multiline = true)
        editor.moveCaret(text.indexOf("declaration80"))
        var visible by mutableStateOf(true)
        HollowUiSurface().use { surface ->
            surface.setContent {
                if (visible) UiCodeEditor(value = text, onChange = {}, state = editor,
                    modifier = Modifier.size(300.px, 150.px))
            }
            var tick = 0L
            fun frames() = repeat(6) { surface.frame(400f, 250f, -1f, -1f, ++tick * 16_000_000L) }
            frames()
            assertTrue(editor.scroll.offsetY > 0f)
            editor.scroll.scrollTo(y = 0f)
            frames()
            visible = false
            frames()
            visible = true
            frames()
            assertEquals(0f, editor.scroll.offsetY, "Switching tabs must preserve manual scrolling")
            visible = false
            frames()
            editor.moveCaret(text.indexOf("declaration90"))
            visible = true
            frames()
            assertTrue(editor.scroll.offsetY > 0f, "Navigation while hidden must reveal the new declaration")
        }
    }

    @Test
    fun `opening sources preserves the declaration position for every line separator`() {
        for (extension in listOf("kt", "java")) {
            for (separator in listOf("\n", "\r\n", "\r", "\n\r\n")) {
                val declaration = if (extension == "kt") "fun declaration() {}" else "class Source { void declaration() {} }"
                val source = "// header${separator}// another line${separator}$declaration"
                val location = DefinitionLocation("library-sources/Source.$extension", source.indexOf("declaration"), source)
                    .withNormalizedLineSeparators()
                val file = HollowIdeModel(testFileTypes()).openReadOnly(location.path, location.text!!)
                val editor = TextFieldState(file.text, multiline = true)
                editor.moveCaret(location.offset)

                assertEquals(location.text, editor.text)
                assertTrue(editor.text.startsWith("declaration", editor.caret))
                assertSame(location, location.withNormalizedLineSeparators())
            }
        }
    }

    @Test
    fun `navigation without attached text keeps the file position`() {
        val location = DefinitionLocation("script.kts", 42)
        assertSame(location, location.withNormalizedLineSeparators())
    }
}
