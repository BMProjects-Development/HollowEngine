package ru.hollowhorizon.hollowengine.common.ui.text

import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.parser.Parser

data class MarkdownImageLength(val value: Float, val percent: Boolean = false)

data class MarkdownImageSource(val url: String, val dark: Boolean? = null)

data class MarkdownImage(
    val src: String,
    val sources: List<MarkdownImageSource> = emptyList(),
    val width: MarkdownImageLength? = null,
    val height: MarkdownImageLength? = null,
    val horizontalPadding: MarkdownImageLength? = null,
    val verticalPadding: MarkdownImageLength? = null,
    val background: String? = null,
    val borderBox: Boolean = false,
) {
    fun candidates(dark: Boolean): List<String> =
        (sources.filter { it.dark == null || it.dark == dark }.map { it.url } + src).filter(String::isNotBlank).distinct()
}

private fun Element.declarations() = attr("style").split(';').mapNotNull { declaration ->
    if (':' !in declaration) null
    else declaration.substringBefore(':').trim().lowercase() to declaration.substringAfter(':').trim()
}.toMap()

private fun String.lengthValue(): MarkdownImageLength? {
    val raw = trim().lowercase()
    val percent = raw.endsWith('%')
    val value = raw.removeSuffix(if (percent) "%" else "px").toFloatOrNull() ?: return null
    if (!value.isFinite() || value !in 0f..65535f) return null
    return MarkdownImageLength(value, percent)
}

private fun Element.image(sources: List<MarkdownImageSource>): MarkdownImage {
    val style = declarations()
    val padding = style["padding"]?.split(Regex("""\s+""")).orEmpty()
    val vertical = padding.firstOrNull()?.lengthValue()
    val horizontal = padding.getOrNull(1)?.lengthValue() ?: vertical
    return MarkdownImage(
        attr("src").trim(), sources,
        style["width"]?.lengthValue() ?: attr("width").lengthValue(),
        style["height"]?.lengthValue() ?: attr("height").lengthValue(),
        horizontal, vertical, style["background-color"] ?: style["background"],
        style["box-sizing"].equals("border-box", true),
    )
}

private val scheme = Regex("""\(\s*prefers-color-scheme\s*:\s*(dark|light)\s*\)""", RegexOption.IGNORE_CASE)

private fun Element.imageSource(): MarkdownImageSource? {
    val media = attr("media").trim()
    val dark = if (media.isEmpty()) null else {
        val match = scheme.matchEntire(media) ?: return null
        match.groupValues[1].equals("dark", true)
    }
    val url = attr("srcset").trim().substringBefore(' ').removeSuffix(",")
    return url.takeIf(String::isNotBlank)?.let { MarkdownImageSource(it, dark) }
}

internal class MarkdownInlineHtml {
    private data class Tag(
        val name: String,
        val style: FormattedTextStyle? = null,
        val href: String? = null,
        val sources: MutableList<MarkdownImageSource>? = null,
    )
    private val open = mutableListOf<Tag>()
    val styles get() = open.mapNotNull { it.style }
    val link get() = open.lastOrNull { it.name == "a" }?.href
    val code get() = open.any { it.name == "code" || it.name == "kbd" || it.name == "samp" }
    val marked get() = open.any { it.name == "mark" }

    fun tag(raw: String, emit: (String, MarkdownImage?) -> Unit): Boolean {
        if (raw.startsWith("<!--")) return true
        val closing = raw.startsWith("</")
        val name = raw.drop(if (closing) 2 else 1).takeWhile { it.isLetterOrDigit() || it == '-' }.lowercase()
        if (name.isEmpty()) return false
        if (closing) {
            if (open.lastOrNull()?.name != name) return false
            open.removeLast()
            return true
        }
        fun element() = Parser.xmlParser().parseInput(raw, "").children().first()
        when (name) {
            "br" -> emit("\n", null)
            "img" -> {
                val image = element() ?: return false
                val sources = open.lastOrNull { it.name == "picture" }?.sources.orEmpty()
                emit(image.attr("alt"), image.image(sources.toList()))
            }
            "picture" -> open += Tag(name, sources = mutableListOf())
            "source" -> {
                val sources = open.lastOrNull { it.name == "picture" }?.sources ?: return false
                element()?.imageSource()?.let(sources::add)
            }
            "a" -> open += Tag(name, href = element()?.attr("href")?.trim())
            "span", "mark", "code", "kbd", "samp" -> open += Tag(name)
            "del" -> open += Tag(name, FormattedTextStyle.Strikethrough)
            "ins" -> open += Tag(name, FormattedTextStyle.Underline)
            "small" -> open += Tag(name, FormattedTextStyle.Scale(0.8f))
            else -> open += Tag(name, FormattedTextParser.openingStyle(raw) ?: return false)
        }
        return true
    }
}

internal class MarkdownHtml(
    private val offset: Int,
    private val inline: (Int, Int) -> List<MarkdownRun>,
) {
    fun parse(raw: String): List<MarkdownBlock> {
        val body = Parser.htmlParser().setTrackPosition(true).parseInput(raw, "").body()
        return blocks(body.childNodes(), null, 0)
    }

    private fun Node.start() = offset + sourceRange().startPos()
    private fun Node.end(): Int {
        val closing = (this as? Element)?.endSourceRange()
        return offset + if (closing != null && closing.isTracked) closing.endPos() else sourceRange().endPos()
    }

    private fun Element.contents(): List<MarkdownRun> {
        val start = offset + sourceRange().endPos()
        val end = if (endSourceRange().isTracked) offset + endSourceRange().startPos() else childNodes().lastOrNull()?.end() ?: start
        return inline(start, end)
    }

    private fun blocks(nodes: List<Node>, inherited: MarkdownAlignment?, depth: Int): List<MarkdownBlock> = buildList {
        var start: Int? = null
        var end = 0
        fun flush() {
            val from = start ?: return
            val runs = inline(from, end)
            if (runs.isNotEmpty()) add(MarkdownBlock(MarkdownBlockKind.PARAGRAPH, MarkdownRange(from, end), runs, alignment = inherited))
            start = null
        }
        for (node in nodes) {
            if (node !is Element || node.normalName() !in blockTags) {
                if (node.sourceRange().isTracked) {
                    if (start == null) start = node.start()
                    end = node.end()
                }
                continue
            }
            flush()
            if (depth >= 64) continue
            val name = node.normalName()
            val align = when ((node.declarations()["text-align"] ?: node.attr("align")).lowercase()) {
                "center" -> MarkdownAlignment.CENTER
                "right", "end" -> MarkdownAlignment.RIGHT
                "left", "start" -> MarkdownAlignment.LEFT
                "justify" -> MarkdownAlignment.JUSTIFY
                else -> if (name == "center") MarkdownAlignment.CENTER else inherited
            }
            val range = MarkdownRange(node.start(), node.end())
            fun children() = blocks(node.childNodes(), align, depth + 1)
            // Да, реализовано весьма всрато, для для уровня MarkDown с поддержкой пары тегов на, как на том же GitHub думаю сойдёт
            when (name) {
                "h1", "h2", "h3", "h4", "h5", "h6" -> add(MarkdownBlock(
                    MarkdownBlockKind.HEADING, range, node.contents(), level = name.last().digitToInt(), alignment = align,
                ))
                "hr" -> add(MarkdownBlock(MarkdownBlockKind.RULE, range))
                "pre" -> {
                    val code = node.children().firstOrNull { it.normalName() == "code" } ?: node
                    val language = code.classNames().firstOrNull { it.startsWith("language-") }?.removePrefix("language-")
                    val run = MarkdownRun(FormattedTextSpan(code.wholeText()), range, code = true)
                    add(MarkdownBlock(MarkdownBlockKind.CODE, range, listOf(run), label = language.orEmpty()))
                }
                "details" -> {
                    val summary = node.children().firstOrNull { it.normalName() == "summary" }
                    val body = blocks(node.childNodes().filterNot { it === summary }, align, depth + 1)
                    add(MarkdownBlock(MarkdownBlockKind.DETAILS, range, summary?.contents().orEmpty(), body,
                        level = if (node.hasAttr("open")) 1 else 0))
                }
                "ul", "ol" -> add(MarkdownBlock(MarkdownBlockKind.LIST, range, children = children(), level = if (name == "ol") 1 else 0))
                "li" -> add(MarkdownBlock(MarkdownBlockKind.ITEM, range, children = children()))
                "blockquote" -> add(MarkdownBlock(MarkdownBlockKind.QUOTE, range, children = children()))
                "table" -> add(MarkdownBlock(MarkdownBlockKind.TABLE, range, children = children()))
                "tr" -> add(MarkdownBlock(MarkdownBlockKind.ROW, range, children = children(),
                    level = if (node.children().any { it.normalName() == "th" }) 1 else 0))
                "th", "td" -> add(MarkdownBlock(MarkdownBlockKind.CELL, range, node.contents(), alignment = align))
                "style", "script", "iframe" -> Unit
                else -> addAll(children())
            }
        }
        flush()
    }

    private companion object {
        val blockTags = setOf("p", "div", "center", "section", "article", "header", "footer", "figure", "figcaption",
            "h1", "h2", "h3", "h4", "h5", "h6", "hr", "pre", "details", "ul", "ol", "li", "blockquote",
            "table", "thead", "tbody", "tfoot", "tr", "th", "td", "style", "script", "iframe")
    }
}

private val alert = Regex("""\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)]\s*""", RegexOption.IGNORE_CASE)

internal fun MarkdownBlock.withAlert(source: String): MarkdownBlock {
    val first = children.firstOrNull()?.takeIf { it.kind == MarkdownBlockKind.PARAGRAPH } ?: return this
    val marker = alert.matchEntire(source.substring(first.range.start, first.range.end).substringBefore('\n')) ?: return this
    val body = first.runs.dropWhile { it.range.start < first.range.start + marker.value.length + 1 }
    return copy(
        label = marker.groupValues[1].uppercase(),
        children = if (body.isEmpty()) children.drop(1) else listOf(first.copy(runs = body)) + children.drop(1),
    )
}
