package ru.hollowhorizon.hollowengine.client.ui.ide.preview

import ru.hollowhorizon.hollowengine.common.scripting.ide.CodeFold
import ru.hollowhorizon.hollowengine.common.ui.text.MarkdownBlock
import ru.hollowhorizon.hollowengine.common.ui.text.MarkdownBlockKind
import ru.hollowhorizon.hollowengine.common.ui.text.MarkdownDocuments

/** Document headings delimit sections, including their lower-level subsections. A heading inside
 * a quote, code fence, list or details block is not a sibling document section. */
internal fun markdownFolds(source: String): List<CodeFold> {
    val headings = MarkdownDocuments.parse(source).blocks.filter { it.kind == MarkdownBlockKind.HEADING }
    data class Section(val heading: MarkdownBlock, val path: List<String>, var end: Int = source.length)
    val sections = ArrayList<Section>(headings.size)
    val open = ArrayDeque<Section>()
    for (heading in headings) {
        while (open.lastOrNull()?.let { it.heading.level >= heading.level } == true) {
            open.removeLast().end = source.lastIndexOf('\n', heading.range.start - 1) + 1
        }
        val title = heading.runs.joinToString("") { it.span.text }
        val segment = "${heading.level}:${title.length}:$title"
        val section = Section(heading, open.lastOrNull()?.path.orEmpty() + segment)
        sections += section
        open.addLast(section)
    }
    val counts = sections.groupingBy { it.path }.eachCount()
    return sections.mapNotNull { section ->
        val heading = section.heading
        var headerEnd = heading.range.end
        while (headerEnd > heading.range.start && source[headerEnd - 1] in "\r\n") headerEnd--
        headerEnd = source.indexOf('\n', headerEnd).takeIf { it >= 0 } ?: source.length
        if (headerEnd > heading.range.start && source[headerEnd - 1] == '\r') headerEnd--
        val headerStart = (source.lastIndexOf('\n', headerEnd - 1) + 1).coerceAtLeast(heading.range.start)
        var end = section.end
        while (end > headerEnd && source[end - 1] in "\r\n") end--
        if (end <= headerEnd || source.substring(headerEnd, end).isBlank()) return@mapNotNull null
        val identity = section.path.takeIf { path ->
            (1..path.size).all { counts[path.take(it)] == 1 }
        }?.joinToString(separator = "", prefix = "markdown:")
        CodeFold(headerStart, end, placeholder = " …", prefixLength = headerEnd - headerStart, identity = identity)
    }
}
