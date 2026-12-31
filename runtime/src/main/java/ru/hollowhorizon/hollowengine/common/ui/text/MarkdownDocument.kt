package ru.hollowhorizon.hollowengine.common.ui.text

import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes as E
import org.intellij.markdown.MarkdownTokenTypes as T
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes as G
import org.intellij.markdown.flavours.gfm.GFMTokenTypes as GT
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser
import org.intellij.markdown.html.entities.Entities
import org.jsoup.parser.Parser

data class MarkdownRange(val start: Int, val end: Int)

data class MarkdownRun(
    val span: FormattedTextSpan,
    val range: MarkdownRange,
    val link: String? = null,
    val code: Boolean = false,
    val image: MarkdownImage? = null,
    val marked: Boolean = false,
)

enum class MarkdownAlignment { LEFT, CENTER, RIGHT, JUSTIFY }

enum class MarkdownBlockKind { PARAGRAPH, HEADING, QUOTE, LIST, ITEM, CODE, RULE, TABLE, ROW, CELL, DETAILS, LITERAL }

data class MarkdownBlock(
    val kind: MarkdownBlockKind,
    val range: MarkdownRange,
    val runs: List<MarkdownRun> = emptyList(),
    val children: List<MarkdownBlock> = emptyList(),
    val level: Int = 0,
    val label: String = "",
    val alignment: MarkdownAlignment? = null,
    val checked: Boolean? = null,
)

enum class MarkdownTokenKind { EMPHASIS, HEADING, CODE, LINK, STRUCTURE, HTML }
data class MarkdownToken(val range: MarkdownRange, val kind: MarkdownTokenKind)
data class MarkdownDocument(val blocks: List<MarkdownBlock>, val tokens: List<MarkdownToken>)

/** JetBrains AST is private to this adapter; UI and editors consume the source-ranged model. */
object MarkdownDocuments {
    fun parse(source: String): MarkdownDocument {
        val parser = MarkdownParser(GFMFlavourDescriptor(), false)
        return Reader(source, parser).read(parser.buildMarkdownTreeFromString(source))
    }

    private class Reader(private val source: String, private val parser: MarkdownParser) {
        private val references = linkedMapOf<String, String>()
        private fun label(raw: String) = decodeMarkdownText(raw.removeSurrounding("[", "]")).trim()
            .replace(Regex("\\s+"), " ").lowercase()

        private fun collectReferences(node: ASTNode) {
            if (node.type == E.LINK_DEFINITION) {
                val key = node.child(E.LINK_LABEL)?.raw()?.let(::label)
                val target = node.child(E.LINK_DESTINATION)?.raw()?.removeSurrounding("<", ">")?.let(::decodeMarkdownText)
                if (key != null && target != null) references.putIfAbsent(key, target)
            } else node.children.forEach(::collectReferences)
        }
        private fun ASTNode.range() = MarkdownRange(startOffset, endOffset)
        private fun ASTNode.raw() = source.substring(startOffset, endOffset)
        private fun ASTNode.child(type: IElementType) = children.firstOrNull { it.type == type }

        private fun ASTNode.destination(): String? = if (type == E.INLINE_LINK) {
            child(E.LINK_DESTINATION)?.raw()?.removeSurrounding("<", ">")?.let(::decodeMarkdownText)
        } else {
            child(E.LINK_LABEL)?.raw()?.let { references[label(it)] }
        }

        fun read(root: ASTNode): MarkdownDocument {
            collectReferences(root)
            val tokens = mutableListOf<MarkdownToken>()
            fun scan(node: ASTNode) {
                val kind = when (node.type) {
                    T.EMPH, GT.TILDE -> MarkdownTokenKind.EMPHASIS
                    T.ATX_HEADER, T.SETEXT_1, T.SETEXT_2 -> MarkdownTokenKind.HEADING
                    E.CODE_SPAN, T.BACKTICK, T.CODE_FENCE_START, T.CODE_FENCE_END, T.CODE_FENCE_CONTENT,
                    T.CODE_LINE, T.FENCE_LANG -> MarkdownTokenKind.CODE
                    T.LBRACKET, T.RBRACKET, T.LPAREN, T.RPAREN -> if (node.parent?.type in linkElements)
                        MarkdownTokenKind.LINK else null
                    E.LINK_DESTINATION, T.AUTOLINK, GT.GFM_AUTOLINK -> MarkdownTokenKind.LINK
                    T.EXCLAMATION_MARK -> if (node.parent?.type == E.IMAGE) MarkdownTokenKind.STRUCTURE else null
                    T.HTML_TAG, T.HTML_BLOCK_CONTENT -> MarkdownTokenKind.HTML
                    T.LIST_BULLET, T.LIST_NUMBER, T.BLOCK_QUOTE, T.HORIZONTAL_RULE, GT.TABLE_SEPARATOR,
                    GT.CHECK_BOX -> MarkdownTokenKind.STRUCTURE
                    else -> null
                }
                if (kind != null) tokens += MarkdownToken(node.range(), kind)
                else node.children.forEach(::scan)
            }
            scan(root)
            return MarkdownDocument(blocks(root.children), tokens)
        }

        private val detailsStart = Regex("""(?is)\s*<details(\s+open(?:\s*=\s*["']?open["']?)?)?\s*>\s*<summary>(.*?)</summary>\s*""")
        private fun ASTNode.detailsOpening() = if (type == E.HTML_BLOCK) detailsStart.matchEntire(raw()) else null
        private fun ASTNode.detailsClosing() = type == E.HTML_BLOCK && raw().trim().equals("</details>", true)

        private fun inlineRange(start: Int, end: Int): List<MarkdownRun> {
            if (end <= start) return emptyList()
            return trimRuns(inlines(parser.parseInline(E.PARAGRAPH, source, start, end)))
        }

        private fun blocks(nodes: List<ASTNode>): List<MarkdownBlock> = buildList {
            var i = 0
            while (i < nodes.size) {
                val node = nodes[i]
                val opening = node.detailsOpening()
                if (opening != null) {
                    var depth = 1
                    var close = i + 1
                    while (close < nodes.size) {
                        if (nodes[close].detailsOpening() != null) depth++
                        if (nodes[close].detailsClosing()) {
                            depth--
                            if (depth == 0) break
                        }
                        close++
                    }
                    if (close < nodes.size) {
                        val summary = opening.groups[2]!!
                        val start = node.startOffset + summary.range.first
                        val end = node.startOffset + summary.range.last + 1
                        add(MarkdownBlock(MarkdownBlockKind.DETAILS,
                            MarkdownRange(node.startOffset, nodes[close].endOffset),
                            inlineRange(start, end), blocks(nodes.subList(i + 1, close)),
                            level = if (opening.groups[1] == null) 0 else 1))
                        i = close + 1
                        continue
                    }
                }
                if (node.type == E.HTML_BLOCK) {
                    addAll(MarkdownHtml(node.startOffset, ::inlineRange).parse(node.raw()))
                } else block(node)?.let(::add)
                i++
            }
        }

        private fun block(node: ASTNode): MarkdownBlock? {
            val heading = listOf(E.ATX_1, E.ATX_2, E.ATX_3, E.ATX_4, E.ATX_5, E.ATX_6).indexOf(node.type) + 1
            if (heading > 0 || node.type == E.SETEXT_1 || node.type == E.SETEXT_2) {
                val content = node.child(T.ATX_CONTENT) ?: node.child(T.SETEXT_CONTENT)
                return MarkdownBlock(MarkdownBlockKind.HEADING, node.range(), content?.let { trimRuns(inlines(it)) }.orEmpty(),
                    level = if (heading > 0) heading else if (node.type == E.SETEXT_1) 1 else 2)
            }
            fun wrapped(kind: MarkdownBlockKind, level: Int = 0, label: String = "") =
                MarkdownBlock(kind, node.range(), children = blocks(node.children), level = level, label = label)
            return when (node.type) {
                E.PARAGRAPH -> MarkdownBlock(MarkdownBlockKind.PARAGRAPH, node.range(), inlines(node))
                E.BLOCK_QUOTE -> wrapped(MarkdownBlockKind.QUOTE).withAlert(source)
                E.ORDERED_LIST, E.UNORDERED_LIST -> wrapped(MarkdownBlockKind.LIST, if (node.type == E.ORDERED_LIST) 1 else 0)
                E.LIST_ITEM -> wrapped(MarkdownBlockKind.ITEM, label = node.children.firstOrNull {
                    it.type == T.LIST_BULLET || it.type == T.LIST_NUMBER
                }?.raw()?.trim().orEmpty()).copy(checked = node.child(GT.CHECK_BOX)?.raw()?.contains("x", true))
                E.CODE_FENCE, E.CODE_BLOCK -> {
                    val body = node.children
                    val code = if (node.type == E.CODE_FENCE) {
                        val start = body.indexOfFirst { it.type == T.EOL } + 1
                        val end = body.indexOfLast { it.type == T.CODE_FENCE_END }.let { if (it < 0) body.size else it }
                        if (start == 0) "" else body.subList(start.coerceAtMost(end), end)
                            .filter { it.type == T.CODE_FENCE_CONTENT || it.type == T.EOL }
                            .joinToString("") { it.raw() }
                    } else body.filter { it.type == T.CODE_LINE || it.type == T.EOL }
                        .joinToString("") { it.raw() }
                    val content = code.replace("\r\n", "\n").removeSuffix("\n")
                    MarkdownBlock(MarkdownBlockKind.CODE, node.range(), listOf(MarkdownRun(FormattedTextSpan(content), node.range(), code = true)),
                        label = node.child(T.FENCE_LANG)?.raw()?.trim().orEmpty())
                }
                T.HORIZONTAL_RULE -> MarkdownBlock(MarkdownBlockKind.RULE, node.range())
                G.TABLE -> {
                    val columns = node.child(GT.TABLE_SEPARATOR)?.raw()?.trim()?.trim('|')?.split('|').orEmpty()
                    val alignments = columns.map { column ->
                        val marker = column.trim()
                        when {
                            marker.startsWith(':') && marker.endsWith(':') -> MarkdownAlignment.CENTER
                            marker.endsWith(':') -> MarkdownAlignment.RIGHT
                            marker.startsWith(':') -> MarkdownAlignment.LEFT
                            else -> null
                        }
                    }
                    val rows = blocks(node.children).map { row ->
                        row.copy(children = row.children.mapIndexed { index, cell -> cell.copy(alignment = alignments.getOrNull(index)) })
                    }
                    MarkdownBlock(MarkdownBlockKind.TABLE, node.range(), children = rows)
                }
                G.HEADER, G.ROW -> wrapped(MarkdownBlockKind.ROW, if (node.type == G.HEADER) 1 else 0)
                GT.CELL -> MarkdownBlock(MarkdownBlockKind.CELL, node.range(), trimRuns(inlines(node)))
                T.EOL, T.WHITE_SPACE, T.BLOCK_QUOTE, T.LIST_BULLET, T.LIST_NUMBER, GT.TABLE_SEPARATOR, GT.CHECK_BOX -> null
                E.LINK_DEFINITION -> null
                else -> if (node.raw().isBlank()) null else MarkdownBlock(MarkdownBlockKind.LITERAL, node.range(),
                    listOf(MarkdownRun(FormattedTextSpan(node.raw()), node.range())))
            }
        }

        private fun trimRuns(runs: List<MarkdownRun>): List<MarkdownRun> {
            val result = runs.toMutableList()
            fun MarkdownRun.whitespace() = image == null && !code && span.text.isBlank() && '\n' !in span.text
            while (result.firstOrNull()?.whitespace() == true) result.removeFirst()
            while (result.lastOrNull()?.whitespace() == true) result.removeLast()
            return result
        }

        private fun inlines(node: ASTNode): List<MarkdownRun> = buildList {
            val html = MarkdownInlineHtml()

            fun visit(n: ASTNode, styles: List<FormattedTextStyle>, link: String? = null) {
                fun emit(text: String, code: Boolean = false, image: MarkdownImage? = null, range: MarkdownRange = n.range()) {
                    if (text.isNotEmpty() || image != null) add(MarkdownRun(
                        FormattedTextSpan(text, styles + html.styles), range, link ?: html.link, code || html.code,
                        image = image, marked = html.marked,
                    ))
                }
                fun tag(raw: String, range: MarkdownRange): Boolean =
                    html.tag(raw) { text, image -> emit(text, image = image, range = range) }

                fun content(style: FormattedTextStyle, delimiter: IElementType) {
                    val inner = n.children.dropWhile { it.type == delimiter }.dropLastWhile { it.type == delimiter }
                    inner.forEach { visit(it, styles + style, link) }
                }
                when (n.type) {
                    E.STRONG -> content(FormattedTextStyle.Bold, T.EMPH)
                    E.EMPH -> content(FormattedTextStyle.Italic, T.EMPH)
                    G.STRIKETHROUGH -> content(FormattedTextStyle.Strikethrough, GT.TILDE)
                    E.CODE_SPAN -> {
                        val raw = n.raw()
                        val ticks = raw.takeWhile { it == '`' }.length
                        var code = raw.substring(ticks, raw.length - ticks).replace("\r\n", "\n").replace('\n', ' ')
                        if (code.startsWith(' ') && code.endsWith(' ') && code.any { it != ' ' }) code = code.drop(1).dropLast(1)
                        emit(code, code = true)
                    }
                    E.IMAGE -> {
                        val inner = n.children.firstOrNull { it.type == E.INLINE_LINK ||
                            it.type == E.FULL_REFERENCE_LINK || it.type == E.SHORT_REFERENCE_LINK }
                        val target = inner?.destination()
                        val alt = inner?.child(E.LINK_TEXT) ?: inner?.child(E.LINK_LABEL)
                        if (target == null || alt == null) emit(n.raw())
                        else emit(inlines(alt).joinToString("") { it.span.text }.removeSurrounding("[", "]"), image = MarkdownImage(target))
                    }
                    E.INLINE_LINK, E.FULL_REFERENCE_LINK, E.SHORT_REFERENCE_LINK -> {
                        val text = n.child(E.LINK_TEXT) ?: n.child(E.LINK_LABEL)
                        val target = n.destination()
                        if (text == null || target == null) emit(n.raw()) else text.children
                            .filterNot { it.type == T.LBRACKET || it.type == T.RBRACKET }
                            .forEach { visit(it, styles, target) }
                    }
                    E.AUTOLINK, GT.GFM_AUTOLINK -> {
                        val url = n.raw().removeSurrounding("<", ">")
                        add(MarkdownRun(FormattedTextSpan(url, styles + html.styles), n.range(), link ?: html.link ?: url,
                            marked = html.marked))
                    }
                    T.HTML_TAG -> {
                        val raw = n.raw()
                        if (!tag(raw, n.range())) emit(raw)
                    }
                    T.HARD_LINE_BREAK -> emit("\n")
                    T.EOL -> emit(" ")
                    T.BLOCK_QUOTE -> Unit
                    T.TEXT, T.ESCAPED_BACKTICKS -> emit(decodeMarkdownText(n.raw()))
                    else -> if (n.children.isEmpty()) emit(n.raw()) else {
                        var i = 0
                        while (i < n.children.size) {
                            val child = n.children[i]
                            if (child.type == T.HTML_TAG) {
                                val name = literalTag.matchEntire(child.raw())?.groupValues?.get(1)
                                if (name != null) {
                                    val end = (i + 1 until n.children.size).firstOrNull {
                                        val close = n.children[it]
                                        close.type == T.HTML_TAG && close.raw().equals("</$name>", true)
                                    }
                                    if (end != null) {
                                        val close = n.children[end]
                                        val literal = source.substring(child.endOffset, close.startOffset)
                                        emit(Parser.unescapeEntities(literal, false), code = true,
                                            range = MarkdownRange(child.startOffset, close.endOffset))
                                        i = end + 1
                                        continue
                                    }
                                }
                            }
                            if (child.type == T.LT) {
                                var end = i + 1
                                while (end < n.children.size && n.children[end].type != T.LT && n.children[end].type != T.GT) end++
                                if (end < n.children.size && n.children[end].type == T.GT &&
                                    tag(source.substring(child.startOffset, n.children[end].endOffset),
                                        MarkdownRange(child.startOffset, n.children[end].endOffset))) {
                                    i = end + 1
                                    continue
                                }
                            }
                            visit(child, styles, link)
                            i++
                        }
                    }
                }
            }
            visit(node, emptyList())
        }

        private companion object {
            val linkElements = setOf(E.INLINE_LINK, E.FULL_REFERENCE_LINK, E.SHORT_REFERENCE_LINK, E.LINK_TEXT, E.LINK_LABEL)
            val literalTag = Regex("""<(code|kbd|samp)\b[^>]*>""", RegexOption.IGNORE_CASE)
        }
    }
}

private fun decodeMarkdownText(raw: String): String = buildString {
    var i = 0
    while (i < raw.length) {
        val ch = raw[i]
        val next = raw.getOrNull(i + 1)
        if (ch == '\\' && next != null && (next in '!'..'/' || next in ':'..'@' || next in '['..'`' || next in '{'..'~')) {
            append(next)
            i += 2
            continue
        }
        if (ch == '&') {
            val end = raw.indexOf(';', i + 1)
            if (end in i + 2..i + 33) {
                val entity = raw.substring(i, end + 1)
                val body = entity.substring(1, entity.length - 1)
                val point = when {
                    body.startsWith("#x", true) && body.length in 3..8 -> body.drop(2).toIntOrNull(16)
                    body.startsWith('#') && body.length in 2..8 -> body.drop(1).toIntOrNull()
                    else -> Entities.map[entity]
                }
                if (point != null) {
                    appendCodePoint(if (point in 1..0x10ffff && point !in 0xd800..0xdfff) point else 0xfffd)
                    i = end + 1
                    continue
                }
            }
        }
        append(ch)
        i++
    }
}

/** A small source edit, not a document reserialization. Source selection uses UTF-16 offsets. */
internal data class MarkdownSelectionEdit(val source: String, val start: Int, val end: Int)

internal fun formatMarkdownSelection(source: String, start: Int, end: Int, delimiter: String): MarkdownSelectionEdit? {
    if (delimiter !in setOf("*", "**") || start < 0 || end < start || end > source.length) return null
    if (start in 1 until source.length && source[start].isLowSurrogate() ||
        end in 1 until source.length && source[end].isLowSurrogate()) return null
    fun intersects(range: MarkdownRange): Boolean =
        if (start == end) start > range.start && start < range.end
        else start < range.end && end > range.start
    fun protectedBlock(block: MarkdownBlock): Boolean =
        (block.kind == MarkdownBlockKind.CODE && intersects(block.range)) ||
            block.runs.any { it.code && intersects(it.range) } ||
            block.children.any(::protectedBlock)
    val blocks = runCatching { MarkdownDocuments.parse(source).blocks }.getOrNull() ?: return null
    if (blocks.any(::protectedBlock)) return null

    val selected = source.substring(start, end)
    if (selected.isNotEmpty() && (selected.first().isWhitespace() || selected.last().isWhitespace() || '\n' in selected)) return null

    val before = start - delimiter.length
    val after = end + delimiter.length
    if (selected.isNotEmpty() && before >= 0 && after <= source.length &&
        source.substring(before, start) == delimiter && source.substring(end, after) == delimiter &&
        source.getOrNull(before - 1) != '*' && source.getOrNull(after) != '*') {
        return MarkdownSelectionEdit(source.replaceRange(before, after, selected), before, before + selected.length)
    }
    return MarkdownSelectionEdit(
        source.replaceRange(start, end, delimiter + selected + delimiter),
        start + delimiter.length, end + delimiter.length,
    )
}
