package ru.hollowhorizon.hollowengine.client.ui.ide.preview

import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollHandle
import ru.hollowhorizon.hollowengine.client.ui.widgets.EditableTextField
import ru.hollowhorizon.hollowengine.client.ui.widgets.TextFieldState
import kotlin.test.*

class MarkdownScrollMapTest {
    @Test
    fun `anchors synchronize sections not percentages and respect both scroll limits`() {
        val map = MarkdownScrollMap(
            listOf(MarkdownScrollPoint(80f, 230f), MarkdownScrollPoint(160f, 270f),
                MarkdownScrollPoint(240f, 600f)),
            sourceLimit = 200f, previewLimit = 400f,
        )
        assertEquals(230f, map.previewAt(80f), 0.01f)
        assertEquals(120f, map.sourceAt(250f), 0.01f)
        assertEquals(400f, map.previewAt(200f), 0.01f)
        assertEquals(200f, map.sourceAt(400f), 0.01f)
        assertEquals(0f, map.sourceAt(-10f), 0.01f)
        assertFalse(MarkdownScrollMap(emptyList(), 0f, 400f).scrollable)
    }

    @Test
    fun `source and preview follow one another without jumping back after subsequent frames`() {
        val sourceText = (1..18).joinToString("\n\n") { i ->
            "# Section$i\n\n" + if (i % 2 == 0) "Long description. ".repeat(18) else "Short."
        }
        val source = TextFieldState(sourceText, multiline = true, initialCaret = 0)
        val preview = UiScrollHandle()
        HollowUiSurface().use { surface ->
            surface.setContent {
                Row(modifier = Modifier.size(100.percent, 100.percent)) {
                    Box(modifier = Modifier.size(50.percent, 100.percent)) {
                        EditableTextField(source, Modifier.size(100.percent, 100.percent))
                    }
                    Box(modifier = Modifier.size(50.percent, 100.percent)) {
                        MarkdownDocumentPreview(sourceText, preview, source, synchronize = true)
                    }
                }
            }
            var tick = 0L
            fun frames(count: Int = 8): HollowUiFrame {
                var frame = surface.frame(600f, 200f, -1f, -1f, ++tick * 16_000_000L)
                repeat(count) { frame = surface.frame(600f, 200f, -1f, -1f, ++tick * 16_000_000L) }
                return frame
            }
            frames()
            assertTrue(source.scroll.range.y > 0f && preview.range.y > 0f)
            val layout = assertNotNull(source.scrollLayout)
            val section = sourceText.indexOf("# Section8\n")
            source.scroll.jumpTo(y = layout.documentYAtOffset(section))
            val frame = frames()
            val heading = assertNotNull(frame.nodes.filterIsInstance<SpanNode>().firstOrNull {
                it.text == "Section8"
            })
            assertTrue(kotlin.math.abs(frame.layout[heading].rect.y - preview.viewport.y) < 30f,
                "same heading should be at the top after source scroll")
            val before = source.scroll.offsetY
            preview.jumpTo(y = preview.range.y)
            frames()
            assertTrue(source.scroll.offsetY > before)
            assertEquals(source.scroll.range.y, source.scroll.offsetY, 1f)
            val stayed = preview.offsetY
            frames()
            assertEquals(stayed, preview.offsetY, 1f)
        }
    }
}
