package ru.hollowhorizon.hollowengine.client.ui

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.style.DefaultUiFontSize
import ru.hollowhorizon.hollowengine.client.ui.style.fontSize
import ru.hollowhorizon.hollowengine.client.ui.style.fontFamily
import ru.hollowhorizon.hollowengine.client.ui.style.foreground
import ru.hollowhorizon.hollowengine.client.ui.text.UiTextLayouter
import ru.hollowhorizon.hollowengine.client.ui.text.UiTextFonts
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiInlineStyle
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiCodeFontFamily
import ru.hollowhorizon.hollowengine.client.ui.text.TextColor
import ru.hollowhorizon.hollowengine.client.ui.ide.toUiColor
import ru.hollowhorizon.hollowengine.common.scripting.ScriptingEnvironment
import ru.hollowhorizon.hollowengine.common.scripting.ide.*
import ru.hollowhorizon.hollowengine.client.ui.text.Underline
import ru.hollowhorizon.hollowengine.client.ui.text.UiTextEffect
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.ui.text.*
import java.net.URI
import java.util.UUID

internal const val MarkdownStyle = "hollowengine:ui/styles/markdown.hss"

/** Native HollowUI Markdown. Links are inert unless the caller handles the explicit click. */
@Composable
fun Markdown(
    value: String,
    id: String? = null,
    tags: Iterable<String> = emptyList(),
    modifier: Modifier? = null,
    onLink: (String) -> Unit = {},
) = Markdown(value, id, tags, modifier, onLink, ::isSafeMarkdownLink)

@Composable
fun Markdown(
    document: MarkdownDocument,
    id: String? = null,
    tags: Iterable<String> = emptyList(),
    modifier: Modifier? = null,
    onLink: (String) -> Unit = {},
) = Markdown(document, id, tags, modifier, onLink, ::isSafeMarkdownLink)

/** Trusted engine consumers may provide a specific internal link policy and observe block placement. */
@Composable
internal fun Markdown(
    value: String,
    id: String? = null,
    tags: Iterable<String> = emptyList(),
    modifier: Modifier? = null,
    onLink: (String) -> Unit = {},
    isLinkAllowed: (String) -> Boolean,
    onBlockPlaced: ((MarkdownRange, UiRect) -> Unit)? = null,
) {
    val document = remember(value) { MarkdownDocuments.parse(value) }
    Markdown(document, id, tags, modifier, onLink, isLinkAllowed, onBlockPlaced)
}

@Composable
internal fun Markdown(
    document: MarkdownDocument,
    id: String? = null,
    tags: Iterable<String> = emptyList(),
    modifier: Modifier? = null,
    onLink: (String) -> Unit = {},
    isLinkAllowed: (String) -> Boolean,
    onBlockPlaced: ((MarkdownRange, UiRect) -> Unit)? = null,
) {
    val loader = LocalMarkdownImageLoader.current
    val scope = rememberCoroutineScope()
    val view = remember(id, loader) { MarkdownViewState(id ?: UUID.randomUUID().toString(), loader, scope) }
    val style = Modifier.style(MarkdownStyle).onResolvedStyle {
        val text = it.foreground
        view.dark = text.red * 0.299f + text.green * 0.587f + text.blue * 0.114f >= 0.5f
    }
    CompositionLocalProvider(LocalMarkdownView provides view) {
        Column(id = id, tags = tags + "markdown", modifier = style.then(modifier ?: Modifier)) {
            document.blocks.forEach { block ->
                if (onBlockPlaced == null) MarkdownBlockView(block, onLink, isLinkAllowed)
                else key(block.range) {
                    Column(modifier = Modifier.size(100.percent, UiLength.Fit)
                        .onPlaced { onBlockPlaced(block.range, it) }) {
                        MarkdownBlockView(block, onLink, isLinkAllowed)
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkdownBlockView(block: MarkdownBlock, onLink: (String) -> Unit, isLinkAllowed: (String) -> Boolean) {
    when (block.kind) {
        MarkdownBlockKind.HEADING, MarkdownBlockKind.PARAGRAPH, MarkdownBlockKind.LITERAL, MarkdownBlockKind.CELL ->
            MarkdownRuns(block, onLink, isLinkAllowed)
        MarkdownBlockKind.CODE -> Column(
            tags = listOf("markdown-code"),
            modifier = Modifier.size(100.percent, UiLength.Fit),
        ) {
            if (block.label.isNotEmpty()) Text(block.label, tags = listOf("markdown-code-label"))
            MarkdownRuns(block, onLink, isLinkAllowed)
        }
        MarkdownBlockKind.QUOTE -> {
            val alert = block.label.lowercase().takeIf(String::isNotEmpty)
            val tags = listOfNotNull("markdown-quote", alert?.let { "markdown-$it" })
            Column(tags = tags, modifier = Modifier.size(100.percent, UiLength.Fit)) {
                if (alert != null) Text("hollowengine.gui.markdown.$alert".lang, tags = listOf("markdown-alert-title"))
                block.children.forEach { MarkdownBlockView(it, onLink, isLinkAllowed) }
            }
        }
        MarkdownBlockKind.LIST -> MarkdownList(block, onLink, isLinkAllowed)
        MarkdownBlockKind.ITEM -> Column(modifier = Modifier.gap(3.px)) {
            block.children.forEach { MarkdownBlockView(it, onLink, isLinkAllowed) }
        }
        MarkdownBlockKind.RULE -> Box(tags = listOf("markdown-rule"), modifier = Modifier.size(100.percent, 1.px))
        MarkdownBlockKind.TABLE -> MarkdownTable(block, onLink, isLinkAllowed)
        MarkdownBlockKind.DETAILS -> {
            var expanded by remember(block.range.start, block.level) { mutableStateOf(block.level == 1) }
            Column(modifier = Modifier.size(100.percent, UiLength.Fit).gap(3.px)) {
                Row(id = "${LocalMarkdownView.current.id}-summary-${block.range.start}",
                    tags = listOf("markdown-summary"), modifier = Modifier.size(100.percent, UiLength.Fit).gap(5.px)
                    .input(hoverable = true, clickable = true).onClick { event ->
                        if (event.button == 0) { expanded = !expanded; event.consume() }
                    }) {
                    Text(if (expanded) "▼" else "▶")
                    Column(modifier = Modifier.grow(1f)) {
                        MarkdownRuns(block, onLink, isLinkAllowed, interactive = false)
                    }
                }
                if (expanded) Column(modifier = Modifier.padding(left = 12.px, top = 2.px, right = 0.px, bottom = 2.px).gap(5.px)) {
                    block.children.forEach { MarkdownBlockView(it, onLink, isLinkAllowed) }
                }
            }
        }
        MarkdownBlockKind.ROW -> Unit
    }
}

@Composable
private fun MarkdownRuns(
    block: MarkdownBlock,
    onLink: (String) -> Unit,
    isLinkAllowed: (String) -> Boolean,
    interactive: Boolean = true,
) {
    val codeLanguage = block.label.takeIf { block.kind == MarkdownBlockKind.CODE }
    val imagesOnly = block.runs.any { it.image != null } &&
        block.runs.all { it.image != null || it.span.text.isBlank() && '\n' !in it.span.text }
    val tags = buildList {
        add("markdown-text")
        if (block.kind == MarkdownBlockKind.HEADING) {
            add("markdown-heading")
            add("markdown-h${block.level}")
        }
        if (imagesOnly) add("markdown-image-row")
    }
    val alignment = block.alignment?.let { UiTextAlign.valueOf(it.name) } ?: UiTextAlign.LEFT
    val prefix = LocalMarkdownView.current.id
    Text(tags = tags, modifier = Modifier.size(100.percent, UiLength.Fit).textWrap(true).textAlign(alignment)) {
        val runs = block.runs
        var index = 0
        while (index < runs.size) {
            val run = runs[index]
            val url = run.link?.takeIf { interactive && isLinkAllowed(it) }
            val id = "$prefix-run-${run.range.start}"
            val clickable = if (url == null) Modifier else Modifier.input(hoverable = true, clickable = true)
                .cursor(UiCursorShape.HAND).onClick { event -> if (event.button == 0) { onLink(url); event.consume() } }
            when {
                run.image != null -> MarkdownImageView(id, run.image, run.span.text, clickable, url != null)
                imagesOnly -> Unit
                url != null -> {
                    val first = index
                    while (index + 1 < runs.size && runs[index + 1].link == url && runs[index + 1].image == null) index++
                    val last = index
                    Text(id = id, tags = listOf("markdown-link"), modifier = clickable) {
                        for (i in first..last) MarkdownSpan(runs[i], codeLanguage, linked = true)
                    }
                }
                else -> MarkdownSpan(run, codeLanguage, linked = false)
            }
            index++
        }
    }
}

@Composable
private fun MarkdownSpan(run: MarkdownRun, codeLanguage: String?, linked: Boolean) {
    val analyzer = if (run.code && markdownCodeLanguage(codeLanguage) == "kotlin")
        ScriptingEnvironment.currentOrNull()?.analyzer else null
    val segments = remember(run, codeLanguage, analyzer) {
        if (run.code) markdownCodeSegments(run.span.text, codeLanguage, analyzer)
        else listOf(MarkdownCodeSegment(run.span.text))
    }
    val content: HollowUiContent = {
        segments.forEach { segment ->
            val effects = buildList<UiTextEffect> {
                if (linked) add(Underline())
                segment.type?.takeUnless { it == TokenType.DEFAULT }?.let { add(TextColor(it.toUiColor())) }
            }
            Span(segment.text, modifier = run.span.styles.toModifier(effects),
                tags = if (run.code) listOf("markdown-code-text") else emptyList())
        }
    }
    when {
        run.marked -> Text(tags = listOf("markdown-mark"), content = content)
        run.code && codeLanguage == null -> Text(tags = listOf("markdown-inline-code"), content = content)
        else -> content()
    }
}

@Composable
private fun MarkdownList(block: MarkdownBlock, onLink: (String) -> Unit, isLinkAllowed: (String) -> Boolean) {
    var fontSize by remember { mutableStateOf(DefaultUiFontSize) }
    var family by remember { mutableStateOf<String?>(null) }
    val markers = remember(block) {
        block.children.mapIndexed { index, item ->
            if (block.level == 1) item.label.ifBlank { "${index + 1}." } else "•"
        }
    }
    val lineHeight = UiTextFonts.resolve(family).lineHeight(fontSize)
    val width = remember(markers, fontSize, family, block) {
        markers.mapIndexed { index, marker ->
            if (block.children[index].checked != null) lineHeight
            else UiTextLayouter.measureTextWidth(marker, fontSize, family)
        }.maxOrNull() ?: 0f
    }
    Column(tags = listOf("markdown-list"), modifier = Modifier.size(100.percent, UiLength.Fit).onResolvedStyle {
        fontSize = it.fontSize
        family = it.fontFamily
    }) {
        block.children.forEachIndexed { index, item ->
            if (item.kind != MarkdownBlockKind.ITEM) {
                MarkdownBlockView(item, onLink, isLinkAllowed)
                return@forEachIndexed
            }
            Row(tags = listOf("markdown-list-row"), modifier = Modifier.size(100.percent, UiLength.Fit)
                .alignItems(vertical = UiAlign.START)) {
                Box(tags = listOf("markdown-marker"), modifier = Modifier.size(width.px, lineHeight.px)
                    .alignItems(UiAlign.END, UiAlign.CENTER)) {
                    if (item.checked != null) Checkbox(item.checked, modifier = Modifier.size(lineHeight.px, lineHeight.px).inputTransparent())
                    else Text(markers[index], modifier = Modifier.textWrap(false))
                }
                Column(tags = listOf("markdown-item-body"), modifier = Modifier.size(0.px, UiLength.Fit).grow(1f)) {
                    item.children.forEach { MarkdownBlockView(it, onLink, isLinkAllowed) }
                }
            }
        }
    }
}

@Composable
private fun MarkdownTable(block: MarkdownBlock, onLink: (String) -> Unit, isLinkAllowed: (String) -> Boolean) {
    var fontSize by remember { mutableStateOf(DefaultUiFontSize) }
    var fontFamily by remember { mutableStateOf<String?>(null) }
    val view = LocalMarkdownView.current
    val widths by remember(block, view) {
        derivedStateOf {
            markdownTableWidths(block, fontSize, fontFamily) { image -> view.texture(view.urls(image)) }
        }
    }
    val totalWidth = widths.sum() + (widths.size - 1).coerceAtLeast(0)
    Column(
        tags = listOf("markdown-table"),
        modifier = Modifier.size(100.percent, UiLength.Fit).clip().onResolvedStyle {
            fontSize = it.fontSize
            fontFamily = it.fontFamily
        }.scrollable(vertical = false, horizontal = true, hasVerticalScrollbar = false, hasHorizontalScrollbar = true),
    ) {
        Column(modifier = Modifier.size(totalWidth.px, UiLength.Fit).gap(1.px)) {
            block.children.filter { it.kind == MarkdownBlockKind.ROW }.forEach { row ->
                Row(modifier = Modifier.size(totalWidth.px, UiLength.Fit).gap(1.px)) {
                    widths.forEachIndexed { index, width ->
                        val tags = listOfNotNull("markdown-table-cell", "markdown-table-header".takeIf { row.level == 1 })
                        Box(tags = tags, modifier = Modifier.size(width.px, UiLength.Fit)) {
                            row.children.getOrNull(index)?.let { MarkdownBlockView(it, onLink, isLinkAllowed) }
                        }
                    }
                }
            }
        }
    }
}

internal fun markdownTableWidths(
    block: MarkdownBlock,
    fontSize: Float,
    fontFamily: String?,
    texture: (MarkdownImage) -> MarkdownImageContent? = { null },
): List<Float> {
    val rows = block.children.filter { it.kind == MarkdownBlockKind.ROW }
    val count = rows.maxOfOrNull { it.children.size } ?: 0
    return List(count) { index ->
        var widestWord = 0f
        val width = rows.maxOfOrNull { row ->
            var widest = 0f
            var current = 0f
            var currentWord = 0f
            row.children.getOrNull(index)?.runs.orEmpty().forEach { run ->
                val image = run.image
                val loaded = image?.let(texture)
                if (image != null && loaded != null) {
                    val w = image.width?.takeUnless { it.percent }?.value
                    val h = image.height?.takeUnless { it.percent }?.value
                    current += w ?: h?.let { it * loaded.width / loaded.height } ?: loaded.width.toFloat()
                    widestWord = maxOf(widestWord, currentWord)
                    currentWord = 0f
                    return@forEach
                }
                val scale = run.span.styles.filterIsInstance<FormattedTextStyle.Scale>().fold(1f) { n, style -> n * style.value }
                val effects = run.span.styles.filterNot { it is FormattedTextStyle.Scale }.map { it.toUiEffect() }
                run.span.text.split('\n').forEachIndexed { i, part ->
                    if (i > 0) { widest = maxOf(widest, current); current = 0f }
                    if (i > 0) { widestWord = maxOf(widestWord, currentWord); currentWord = 0f }
                    val family = if (run.code) UiCodeFontFamily else fontFamily
                    val style = UiInlineStyle(effects)
                    current += UiTextLayouter.measureStyledTextWidth(part, fontSize * scale, family, style)
                    var start = 0
                    while (start < part.length) {
                        if (part[start].isWhitespace()) {
                            widestWord = maxOf(widestWord, currentWord)
                            currentWord = 0f
                            start++
                        } else {
                            var end = start + 1
                            while (end < part.length && !part[end].isWhitespace()) end++
                            currentWord += UiTextLayouter.measureStyledTextWidth(part.substring(start, end), fontSize * scale, family, style)
                            start = end
                        }
                    }
                }
            }
            widestWord = maxOf(widestWord, currentWord)
            maxOf(widest, current)
        } ?: 0f
        maxOf((width + 8f).coerceIn(56f, 320f), widestWord + 8f)
    }
}

/** Don't route raw HTML, file:, javascript:, or unresolved KDoc refs to a URI handler. */
internal fun isSafeMarkdownLink(url: String): Boolean = runCatching {
    val uri = URI(url)
    uri.scheme?.lowercase() in setOf("https", "http") && !uri.host.isNullOrBlank() && uri.userInfo == null
}.getOrDefault(false)
