package ru.hollowhorizon.hollowengine.client.ui.layout

import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollState
import ru.hollowhorizon.hollowengine.client.ui.style.UiModifierResolver
import ru.hollowhorizon.hollowengine.client.ui.text.UiTextRun
import kotlin.test.assertEquals

class WhitespacePreservationTest {
    private fun span(text: String, mode: UiWhitespace? = null, width: Int = 1000): UiLayoutNode {
        val mods = mode?.let { listOf(Modifier.whitespace(it)) }.orEmpty()
        val span = SpanNode(text, modifiers = mods)
        val container = BoxNode(
            measurePolicy = UiMeasurePolicies.InlineFlow,
            modifiers = listOf(Modifier.size(width.px, UiLength.Auto)),
        ).also { it.children.add(span) }
        val root = BoxNode(measurePolicy = UiMeasurePolicies.Column, modifiers = listOf(TestFontStyle)).also { it.children.add(container) }
        UiModifierResolver().resolve(root)
        val layout = UiLayoutPipeline().compute(root, 1000f, 1000f, UiScrollState())
        return layout.nodes.getValue(span)
    }

    private fun UiLayoutNode.wordX(index: Int): Float =
        textLayout!!.lines[0].fragments.filterIsInstance<UiTextRun>()[index].x

    @Test
    fun `default spacing keeps word separation without indenting a wrapped line`() {
        val single = span("a b").wordX(1)
        val triple = span("a   b").wordX(1)
        assertEquals(single * 2f, triple, 0.1f)
        val wrapped = span("  a   b  ", width = 24).textLayout!!
        assertEquals(2, wrapped.lines.size)
        for (line in wrapped.lines) {
            assertEquals(0f, line.fragments.filterIsInstance<UiTextRun>().single().x, 0.1f)
        }
    }

    @Test
    fun `collapse folds an inner run of spaces into one`() {
        // "a" (6) + one space (6) => "b" at 12.
        assertEquals(13.333f, span("a  b", UiWhitespace.COLLAPSE).wordX(1), 0.5f)
    }

    @Test
    fun `preserve keeps every inner space`() {
        // "a" (6) + two spaces (12) => "b" at 18.
        assertEquals(20f, span("a  b", UiWhitespace.PRESERVE).wordX(1), 0.5f)
    }

    @Test
    fun `collapse drops leading spaces`() {
        assertEquals(0f, span("  a", UiWhitespace.COLLAPSE).wordX(0), 0.5f)
    }

    @Test
    fun `preserve keeps leading indentation and the span box covers it`() {
        val node = span("  a", UiWhitespace.PRESERVE)
        assertEquals(13.333f, node.wordX(0), 0.5f, "'a' sits after two 6.667px spaces")
        assertEquals(20f, node.rect.width, 0.5f, "box spans the indent plus the glyph")
    }
}
