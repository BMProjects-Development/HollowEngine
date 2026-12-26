package ru.hollowhorizon.hollowengine.client.ui

import ru.hollowhorizon.hollowengine.common.ui.text.*
import kotlin.test.*

class MarkdownImagesTest {
    @Test
    fun codeExamplesKeepImageSyntaxLiteralAndMarksEndAtTheClosingTag() {
        val source = "Read <mark>here</mark> <code>![badge](badge.svg) &amp; **bold**</code>"
        val runs = MarkdownDocuments.parse(source).blocks.single().runs
        assertEquals("here", runs.single { it.marked }.span.text)
        assertTrue(runs.none { it.image != null })
        assertEquals("![badge](badge.svg) & **bold**", runs.single { it.code }.span.text)
    }

    @Test
    fun tableColumnAlignmentAlsoAppliesToHeaderAndImageCells() {
        val source = "| Left | Center | Right |\n| :-- | :-: | --: |\n| x | ![](badge.png) | 12 |"
        val table = MarkdownDocuments.parse(source).blocks.single()
        val expected = listOf(MarkdownAlignment.LEFT, MarkdownAlignment.CENTER, MarkdownAlignment.RIGHT)
        assertEquals(2, table.children.size)
        table.children.forEach { row -> assertEquals(expected, row.children.map { it.alignment }) }
        assertEquals("badge.png", table.children.last().children[1].runs.single().image?.src)
    }

    @Test
    fun windowsCodeFencesKeepTheirLanguageAndLiteralSyntax() {
        val document = MarkdownDocuments.parse("```java\r\nint x = 1;\r\n\r\n// ![icon](image.png)\r\n```")
        val block = document.blocks.single()
        assertEquals("java", block.label)
        assertEquals("int x = 1;\n\n// ![icon](image.png)", block.runs.single().span.text)
        assertNull(block.runs.single().image)
    }

    @Test
    fun compactHtmlDetailsDoNotExposeTagsOrExecuteCodeSamples() {
        val source = """<details open><summary><strong>Example</strong></summary><pre><code class="language-java">&lt;img src="x"&gt;</code></pre></details>"""
        val block = MarkdownDocuments.parse(source).blocks.single()
        assertEquals(MarkdownBlockKind.DETAILS, block.kind)
        assertEquals("Example", block.runs.single().span.text)
        val pre = block.children.single()
        assertEquals("java", pre.label)
        assertEquals("""<img src="x">""", pre.runs.single().span.text)
        assertNull(pre.runs.single().image)
    }

    @Test
    fun linkedAndReferenceImagesKeepTheirOwnDestinationAndAltText() {
        val source = "[![**Build** &amp; tests][badge]](https://example.org) ![](icon.png)\n\n[badge]: https://example.org/badge.svg"
        val runs = MarkdownDocuments.parse(source).blocks.single().runs.filter { it.image != null }
        assertEquals(2, runs.size, runs.toString())
        assertEquals("Build & tests", runs.first().span.text)
        assertEquals("https://example.org/badge.svg", runs.first().image?.src)
        assertEquals("https://example.org", runs.first().link)
        assertEquals("icon.png", runs.last().image?.src)
        assertNull(runs.last().link)
        assertEquals("![](icon.png)", source.substring(runs.last().range.start, runs.last().range.end))
    }

    @Test
    fun readmeBannerBadgesAndPictureKeepAlignmentAndClickTargets() {
        val source = """
            <p align="center">
              <img src="logo.webp"
                   style="background-color: #110E11; padding: 0 20%; width: 100%; box-sizing: border-box;" alt="Logo">
              <h1 align="center">Hollow Engine</h1>
            </p>

            <p align="center">
              <a href="https://example.org/a"><img src="https://badges.org/stars?style=badge&color=red" alt="Stars"></a>
              <img src="grade.svg" alt="Grade">
            </p>

            <div align = center>
            <a href="https://example.org/chart">
              <picture>
                <source media="(prefers-color-scheme: dark)" srcset="dark.svg" />
                <source media="(prefers-color-scheme: light)" srcset="light.svg" />
                <img alt="Chart" src="fallback.svg" />
              </picture>
            </a>
            </div>
        """.trimIndent()
        for (text in listOf(source, source.replace("\n", "\r\n"))) {
            val blocks = MarkdownDocuments.parse(text).blocks
            assertEquals(4, blocks.size, blocks.toString())
            assertTrue(blocks.all { it.alignment == MarkdownAlignment.CENTER }, blocks.toString())
            assertEquals(MarkdownBlockKind.HEADING, blocks[1].kind)
            assertEquals("Hollow Engine", blocks[1].runs.joinToString("") { it.span.text })
            val runs = blocks.flatMap { it.runs }.filter { it.image != null }
            assertEquals(listOf("Logo", "Stars", "Grade", "Chart"), runs.map { it.span.text }, blocks.toString())
            assertEquals(MarkdownImageLength(20f, true), runs.first().image?.horizontalPadding)
            assertEquals("https://example.org/a", runs[1].link)
            assertEquals("https://badges.org/stars?style=badge&color=red", runs[1].image?.src)
            assertNull(runs[2].link)
            assertEquals("https://example.org/chart", runs[3].link)
            assertEquals(listOf("dark.svg", "fallback.svg"), runs.last().image?.candidates(true))
            assertEquals(listOf("light.svg", "fallback.svg"), runs.last().image?.candidates(false))
            runs.forEach { assertTrue(text.substring(it.range.start, it.range.end).startsWith("<img")) }
        }
    }

    @Test
    fun inlineHtmlStylesAndLineBreaksCanBeNestedInMarkdown() {
        val runs = MarkdownDocuments.parse("Hi <a href='https://x.org'><del>**old**</del><br />new</a> <kbd>F1</kbd>").blocks.single().runs
        assertEquals("Hi old\nnew F1", runs.joinToString("") { it.span.text })
        val old = runs.single { it.span.text == "old" }
        assertTrue(FormattedTextStyle.Bold in old.span.styles && FormattedTextStyle.Strikethrough in old.span.styles)
        assertEquals("https://x.org", old.link)
        assertTrue(runs.last().code)
        assertNull(runs.last().link)
    }

    @Test
    fun alertAndTaskMarkersAreNotRepeatedInTheBody() {
        val (quote, list) = MarkdownDocuments.parse("> [!NOTE]\n> **Body**\n\n- [x] Done\n- [ ] Open").blocks
        assertEquals("NOTE", quote.label, quote.toString())
        assertEquals("Body", quote.children.single().runs.joinToString("") { it.span.text }.trim())
        assertEquals(listOf(true, false), list.children.map { it.checked }, list.toString())
    }
}
