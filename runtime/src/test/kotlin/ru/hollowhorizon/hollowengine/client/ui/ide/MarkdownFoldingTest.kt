package ru.hollowhorizon.hollowengine.client.ui.ide

import ru.hollowhorizon.hollowengine.client.ui.ide.preview.markdownFolds
import ru.hollowhorizon.hollowengine.client.ui.widgets.TextFieldFolding
import kotlin.test.*

class MarkdownFoldingTest {
    @Test
    fun `section folding hides subsections and stops before the next sibling`() {
        val text = "# First\nintro\n## Child\nbody\n# Second\nlast"
        val folds = markdownFolds(text)
        assertEquals(3, folds.size)
        val (first, child, second) = folds
        assertEquals("# First", text.substring(first.start, first.start + first.prefixLength))
        assertEquals(text.indexOf("\n# Second"), first.end)
        assertEquals(text.indexOf("## Child"), child.start)
        assertEquals(first.end, child.end)
        assertEquals(text.indexOf("# Second"), second.start)
        assertEquals(text.length, second.end)

        val folding = TextFieldFolding()
        folding.update(text, folds)
        folding.toggle(child)
        folding.toggle(first)
        assertEquals(setOf(1, 2, 3), folding.projection().hiddenLines)
        folding.toggle(first)
        assertEquals(setOf(3), folding.projection().hiddenLines)
        assertTrue(folding.isCollapsed(child))
    }

    @Test
    fun `setext heading preserves title and underline and fences are not headings`() {
        val text = "Title\n=====\n\n```md\n# Fake\n```\n\n## Empty\n"
        val fold = markdownFolds(text).single()
        assertEquals("=====", text.substring(fold.start, fold.start + fold.prefixLength))
        assertTrue(text.substring(fold.start + fold.prefixLength, fold.end).contains("# Fake"))
        assertTrue(text.substring(fold.start + fold.prefixLength, fold.end).contains("## Empty"))
        val folding = TextFieldFolding()
        folding.update(text, listOf(fold))
        folding.toggle(fold)
        assertFalse(0 in folding.projection().hiddenLines)
        assertFalse(1 in folding.projection().hiddenLines)
        assertTrue(4 in folding.projection().hiddenLines)
    }

    @Test
    fun `stable choices restore after edits and reopen while ambiguous paths stay session local`() {
        val original = "# Parent\n## Child\ntext\n# Same\n## Other\ntext\n# Same\ntext"
        val folds = markdownFolds(original)
        assertNotNull(folds[0].identity)
        assertNotNull(folds[1].identity)
        assertTrue(folds.drop(2).all { it.identity == null })
        val folding = TextFieldFolding()
        var choices = emptyMap<String, Boolean>()
        folding.onChoicesChanged = { choices = it }
        folding.update(original, folds)
        folding.toggle(folds[1])
        folding.toggle(folds[2])
        assertEquals(mapOf(requireNotNull(folds[1].identity) to true), choices)

        val edited = "Intro 😀\n\n" + original.replace("text", "Longer text")
        val editedFolds = markdownFolds(edited)
        val reopened = TextFieldFolding()
        reopened.restoreChoices(choices)
        reopened.update(edited, editedFolds)
        assertFalse(reopened.isCollapsed(editedFolds[0]))
        assertTrue(reopened.isCollapsed(editedFolds[1]))
        assertFalse(reopened.isCollapsed(editedFolds[2]))
    }

    @Test
    fun `CRLF and indented headings do not consume the next visible row`() {
        val text = "# A  \r\nbody\r\n  # B\r\nlast"
        val (first, second) = markdownFolds(text)
        assertEquals("# A  ", text.substring(first.start, first.start + first.prefixLength))
        assertEquals(text.indexOf("\r\n  # B"), first.end)
        assertTrue(second.start >= text.indexOf("  # B"))
        val folding = TextFieldFolding()
        folding.update(text, listOf(first, second))
        folding.toggle(first)
        assertEquals(setOf(1), folding.projection().hiddenLines)
    }

    @Test
    fun `adjacent empty headings and whitespace-only sections are not foldable`() {
        assertTrue(markdownFolds("# A\n\n# B\n\n").isEmpty())
    }
}
