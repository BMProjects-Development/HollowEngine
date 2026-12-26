package ru.hollowhorizon.hollowengine.client.ui

import ru.hollowhorizon.hollowengine.common.scripting.ide.*
import ru.hollowhorizon.hollowengine.common.ui.text.MarkdownDocuments
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertNotNull

class MarkdownEdgeTest {
    @Test
    fun `table scrolls horizontally only with aligned columns and fits a wide viewport`() {
        val document = MarkdownDocuments.parse("""
            | Name | Value | Description |
            | --- | --- | --- |
            | A | 123 | A longer value which wants room |
            | B | 4 | short |
        """.trimIndent())
        HollowUiSurface().use { surface ->
            surface.setContent { Markdown(document, modifier = Modifier.size(100.percent, UiLength.Fit)) }
            var tick = 0L
            fun frame(width: Float) = surface.frame(width, 400f, -1f, -1f, ++tick * 16_000_000L)
            repeat(4) { frame(180f) }
            val narrow = frame(180f)
            val table = narrow.nodes.single { "markdown-table" in it.tags }
            assertTrue(narrow.layout[table].scrollRange.x > 0f, "narrow table should overflow horizontally")
            assertEquals(0f, narrow.layout[table].scrollRange.y)
            val rows = narrow.nodes.filter { "markdown-table-cell" in it.tags }.chunked(3)
            assertEquals(3, rows.size)
            val header = rows.first().map { narrow.layout[it].rect }
            rows.drop(1).forEach { row ->
                row.forEachIndexed { index, node ->
                    assertEquals(header[index].x, narrow.layout[node].rect.x)
                    assertEquals(header[index].width, narrow.layout[node].rect.width)
                }
            }
            val scroll = assertNotNull(table.scrollHandle())
            scroll.jumpTo(x = narrow.layout[table].scrollRange.x)
            val scrolled = frame(180f)
            assertTrue(scrolled.layout[table].scrollOffset.x > 0f)
            val lastCell = rows.first().last()
            val lastRect = scrolled.layout[lastCell].rect
            assertTrue(lastRect.x + lastRect.width <= scrolled.layout[table].content.x +
                scrolled.layout[table].content.width + 1f, "right edge is reachable")
            repeat(4) { frame(1000f) }
            val wide = frame(1000f)
            val wideTable = wide.nodes.single { "markdown-table" in it.tags }
            assertEquals(0f, wide.layout[wideTable].scrollRange.x)
            assertEquals(0f, wide.layout[wideTable].scrollRange.y)
        }
    }

    @Test
    fun `existing lexer colors fenced java and preserves exact code including blank lines`() {
        val text = "int count = 42;\n\n// comment"
        val segments = markdownCodeSegments(text, "java", null)
        assertEquals(text, segments.joinToString("") { it.text })
        assertTrue(segments.any { it.text == "int" && it.type == TokenType.KEYWORD })
        assertTrue(segments.any { it.text == "42" && it.type == TokenType.NUMERIC_LITERAL })
        assertTrue(segments.any { it.type == TokenType.COMMENT })
        assertEquals(listOf(MarkdownCodeSegment(text)), markdownCodeSegments(text, "unknown", null))
    }

    @Test
    fun `inline Kotlin uses optional syntax-only analyzer and remains plain without compiler`() {
        val source = "val x = 1"
        assertEquals(listOf(MarkdownCodeSegment(source)), markdownCodeSegments(source, null, null))
        var calls = 0
        val analyzer = object : ScriptingAnalyzer {
            override fun highlight(name: String, text: String, offset: Int): List<TextLine> = error("No full analysis")
            override fun diagnostic(name: String, text: String): List<Diagnostic> = error("No diagnostics")
            override fun kotlinSyntax(text: String): KotlinSyntax {
                calls++
                return KotlinSyntax(valid = true, tokens = listOf(KotlinToken(0, 3, TokenType.KEYWORD)))
            }
        }
        val segments = markdownCodeSegments(source, null, analyzer)
        assertEquals(1, calls)
        assertEquals(source, segments.joinToString("") { it.text })
        assertEquals(TokenType.KEYWORD, segments.first().type)
    }
}
