import ru.hollowhorizon.hollowengine.common.ide.session.insight.normalizeDocumentationComment
import ru.hollowhorizon.hollowengine.common.ide.session.insight.formatDocumentationTags
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DocumentationCommentTest {
    @Test
    fun `comment stars do not remove nested markdown indentation`() {
        val comment = listOf(
            "/**",
            " * Description",
            " *",
            " * - Item",
            " *   - Nested",
            " *",
            " *     code()",
            " */",
        ).joinToString("\n")
        assertEquals("Description\n\n- Item\n  - Nested\n\n    code()", normalizeDocumentationComment(comment))
    }

    @Test
    fun `documentation tags become labelled paragraphs without converting fenced or indented code`() {
        val lines = listOf(
            "Description", "@param name a value", "  - details", "@return result",
            "", "```kotlin", "@param notATag", "```", "    @throws alsoCode",
            "@throws IllegalStateException bad value", "@receiver context", "@see other",
        ).joinToString("\n")
        val expected = listOf(
            "Description", "", "**Parameter:** name a value", "  - details", "", "**Returns:** result",
            "", "```kotlin", "@param notATag", "```", "    @throws alsoCode", "",
            "**Throws:** IllegalStateException bad value", "", "**Receiver:** context", "", "**See also:** other",
        ).joinToString("\n")
        assertEquals(expected, formatDocumentationTags(lines))
    }

    @Test
    fun `plain and blank documentation remain compatible`() {
        assertEquals("Hello", normalizeDocumentationComment("/** Hello */"))
        assertEquals("**Bold**", normalizeDocumentationComment("/** **Bold** */"))
        assertEquals("**Bold**\n\n- Item", normalizeDocumentationComment("/** **Bold**\n *\n * - Item\n */"))
        assertNull(normalizeDocumentationComment("/** */"))
    }
}
