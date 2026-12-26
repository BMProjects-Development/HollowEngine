package ru.hollowhorizon.hollowengine.client.ui

import ru.hollowhorizon.hollowengine.client.ui.style.textEffects
import ru.hollowhorizon.hollowengine.client.ui.text.Bold
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.markdownFormat
import ru.hollowhorizon.hollowengine.client.ui.widgets.TextFieldState
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiKeyInput
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiTextCaret
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MarkdownViewTest {
    @Test
    fun `native Markdown link is clickable but unsafe destination is inert`() {
        val clicks = mutableListOf<String>()
        HollowUiSurface().use { surface ->
            surface.setContent {
                Markdown("**Bold** [Safe](https://example.com) [Unsafe](javascript:alert)",
                    modifier = Modifier.size(350.px, UiLength.Fit), onLink = { clicks += it })
            }
            var tick = 0L
            fun frame() = surface.frame(400f, 200f, -1f, -1f, ++tick * 16_000_000L)
            repeat(4) { frame() }
            val current = frame()
            val spans = current.nodes.filterIsInstance<SpanNode>()
            assertTrue(spans.single { it.text == "Bold" }.resolvedSnapshot.textEffects.any { it is Bold })
            fun click(text: String) {
                val node = spans.single { it.text == text }
                val rect = current.layout[node].rect
                assertTrue(rect.width > 0f && rect.height > 0f)
                val x = rect.x + rect.width / 2f
                val y = rect.y + rect.height / 2f
                surface.runtime.mouseClicked(x, y, 0)
                surface.runtime.mouseReleased(x, y, 0)
                frame()
            }
            click("Safe")
            click("Unsafe")
            assertEquals(listOf("https://example.com"), clicks)
        }
    }

    @Test
    fun `external callbacks only accept HTTP URLs with a real host`() {
        assertTrue(isSafeMarkdownLink("https://example.com/path#heading"))
        assertTrue(!isSafeMarkdownLink("javascript:alert(1)"))
        assertTrue(!isSafeMarkdownLink("file:///tmp/test"))
        assertTrue(!isSafeMarkdownLink("https://"))
    }
    @Test
    fun `source format shortcut is a single undo operation`() {
        val original = "До plain <unknown>x</unknown>\n\n```\n*literal*\n```"
        val state = TextFieldState(original, multiline = true)
        val start = original.indexOf("plain")
        state.setCarets(listOf(UiTextCaret(start + 5, start)))
        val key = UiKeyInput(UiEvent(UiEventKind.KEY_PRESSED, BoxNode(),
            key = GLFW.GLFW_KEY_B, modifiers = GLFW.GLFW_MOD_CONTROL))
        assertTrue(state.markdownFormat(key))
        assertEquals(original.replace("plain", "**plain**"), state.text)
        assertTrue(state.undo())
        assertEquals(original, state.text)
    }
    @Test
    fun `details body toggles through actual surface input`() {
        HollowUiSurface().use { surface ->
            surface.setContent {
                Markdown("<details>\n<summary>Open</summary>\n\nHidden body\n\n</details>",
                    modifier = Modifier.size(350.px, UiLength.Fit))
            }
            var tick = 0L
            fun frame() = surface.frame(400f, 200f, -1f, -1f, ++tick * 16_000_000L)
            repeat(4) { frame() }
            val initial = frame()
            assertTrue(initial.nodes.filterIsInstance<SpanNode>().none { "Hidden" in it.text })
            val summary = initial.nodes.single { "markdown-summary" in it.tags }
            val rect = initial.layout[summary].rect
            assertTrue(rect.width > 0f && rect.height > 0f)
            surface.runtime.mouseClicked(rect.x + 5f, rect.y + rect.height / 2f, 0)
            surface.runtime.mouseReleased(rect.x + 5f, rect.y + rect.height / 2f, 0)
            repeat(4) { frame() }
            val visibleText = frame().nodes.filterIsInstance<SpanNode>().joinToString("") { it.text }
            assertTrue("Hidden body" in visibleText, "Expanded details must render the full body: $visibleText")
        }
    }
}
