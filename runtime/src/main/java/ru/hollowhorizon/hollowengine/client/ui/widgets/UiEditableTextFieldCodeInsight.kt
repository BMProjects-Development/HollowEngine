package ru.hollowhorizon.hollowengine.client.ui.widgets

import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.toUiColor
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollHandle
import ru.hollowhorizon.hollowengine.client.ui.style.parseColor
import ru.hollowhorizon.hollowengine.client.ui.text.UiTextLayouter
import ru.hollowhorizon.hollowengine.common.scripting.ide.DefinitionLocation
import ru.hollowhorizon.hollowengine.common.scripting.ide.TokenType
import ru.hollowhorizon.hollowengine.common.utils.openUrl

internal data class EditableFieldHoverTarget(val offset: Int)

internal class EditableFieldCodeInsightState {
    private var signatureIdentity: SignatureIdentity? = null
    private var dismissedSignature: SignatureIdentity? = null

    var signatureHelp by mutableStateOf<UiTextSignatureHelp?>(null)
        private set

    fun publishSignature(
        text: String,
        caret: Int,
        provider: UiSignatureHelpProvider,
        help: UiTextSignatureHelp?,
    ) {
        val identity = SignatureIdentity(text, caret, provider)
        signatureIdentity = identity
        signatureHelp = help?.takeUnless { identity == dismissedSignature }
    }

    fun clearSignature() {
        signatureIdentity = null
        dismissedSignature = null
        signatureHelp = null
    }

    fun dismissSignature(): Boolean {
        if (signatureHelp == null) return false
        dismissedSignature = signatureIdentity
        signatureHelp = null
        return true
    }

    private data class SignatureIdentity(
        val text: String,
        val caret: Int,
        val provider: UiSignatureHelpProvider,
    )
}

@Composable
internal fun EditableFieldCodeInsight(
    state: EditableFieldCodeInsightState,
    text: String,
    caret: Int,
    focused: Boolean,
    completionVisible: Boolean,
    hoverTarget: EditableFieldHoverTarget?,
    signatureProvider: UiSignatureHelpProvider?,
    hoverProvider: UiHoverInfoProvider?,
    revision: Long,
    layout: EditableFieldLayout,
    scrollState: UiScrollHandle,
    contentOffsetX: Float,
    onDocumentationLink: ((DefinitionLocation) -> Unit)? = null,
) {
    LaunchedEffect(text, caret, focused, completionVisible, signatureProvider, revision) {
        if (focused && signatureProvider != null) {
            if (completionVisible) return@LaunchedEffect
            val context = UiCompletionContext(text, caret)
            val help = if (signatureProvider is UiDeferredSignatureHelpProvider) {
                // A completed empty result closes the popup; a pending one preserves it.
                val result = signatureProvider.query(context) ?: return@LaunchedEffect
                result.help
            } else signatureProvider.help(context)
            state.publishSignature(
                text = text,
                caret = caret,
                provider = signatureProvider,
                help = help,
            )
        } else {
            state.clearSignature()
        }
    }
    state.signatureHelp?.takeIf { it.signatures.isNotEmpty() }?.let { help ->
        EditableFieldSignatureHelpPopup(help, layout, scrollState, contentOffsetX, !completionVisible && focused)
    }

    var requestOffset by remember(text, hoverProvider, completionVisible) { mutableStateOf<Int?>(null) }
    var hoverInfo by remember(text, hoverProvider, completionVisible) { mutableStateOf<UiTextHoverInfo?>(null) }
    var popupBounds by remember(text, hoverProvider, completionVisible) { mutableStateOf(UiRect.Zero) }
    val popupHovered = hoverInfo != null && popupBounds.width > 0f && LocalPointer.current.let {
        popupBounds.contains(it.x, it.y)
    }
    LaunchedEffect(text, hoverTarget?.offset, hoverProvider, completionVisible, popupHovered) {
        if (completionVisible || hoverProvider == null) return@LaunchedEffect
        val offset = hoverTarget?.offset
        val current = hoverInfo
        if (current != null) {
            if (popupHovered || (offset != null && offset in current.start until current.end)) return@LaunchedEffect
            delay(EditorHoverExitDelayMillis)
            hoverInfo = null
            popupBounds = UiRect.Zero
        }
        requestOffset = null
        if (offset == null) return@LaunchedEffect
        delay(EditorHoverDelayMillis)
        requestOffset = offset
    }
    LaunchedEffect(text, requestOffset, hoverProvider, revision, completionVisible) {
        val offset = requestOffset
        if (!completionVisible && offset != null && hoverProvider != null) {
            hoverInfo = hoverProvider.hover(UiCompletionContext(text, offset))
        }
    }
    hoverInfo?.let { info ->
        EditableFieldHoverPopup(info, layout, scrollState, contentOffsetX, !completionVisible, onDocumentationLink) { popupBounds = it }
    }
}

@Composable
private fun EditableFieldSignatureHelpPopup(
    help: UiTextSignatureHelp,
    layout: EditableFieldLayout,
    scrollState: UiScrollHandle,
    contentOffsetX: Float,
    visible: Boolean,
) {
    val anchor = layout.caretAt(help.anchor)
    val at = scrollState.toScreen(contentOffsetX + anchor.x - scrollState.offsetX, anchor.y - scrollState.offsetY)
    Popup(
        anchorBounds = UiRect(at.x, at.y, 0f, layout.fontSize * scrollState.screenScale),
        alignment = UiPopupAlignment(
            anchorVertical = UiAlign.START,
            popupVertical = UiAlign.END,
            offsetY = -CodeInsightPopupGap,
        ),
        id = "editable-text-field-signature-help",
        visible = visible,
        tags = listOf("ide-code-insight-popup", "ide-signature-help"),
        modifier = codeInsightPopupModifier(layout, scrollState.viewport),
        dismissOnOutside = false,
    ) {
        Column(modifier = Modifier.size(UiLength.Fit, UiLength.Fit).gap(3.px)) {
            help.signatures.take(CodeInsightMaxVisibleSignatures).forEach { signature ->
                SignatureText(signature, help.activeParameter)
            }
            val hidden = help.signatures.size - CodeInsightMaxVisibleSignatures
            if (hidden > 0) {
                Text("+$hidden overloads", modifier = Modifier.foreground(CodeInsightDocumentation))
            }
        }
    }
}

@Composable
private fun SignatureText(signature: UiTextSignature, activeParameter: Int) {
    CodeInsightText(
        text = signature.label,
        highlights = signature.highlights,
        visibleRange = signature.presentation,
        activeRange = signature.parameters.getOrNull(activeParameter),
    )
}

@Composable
private fun EditableFieldHoverPopup(
    info: UiTextHoverInfo,
    layout: EditableFieldLayout,
    scrollState: UiScrollHandle,
    contentOffsetX: Float,
    visible: Boolean,
    onDocumentationLink: ((DefinitionLocation) -> Unit)?,
    onBoundsChanged: (UiRect) -> Unit,
) {
    val start = layout.caretAt(info.start)
    val end = layout.caretAt(info.end)
    val at = scrollState.toScreen(contentOffsetX + start.x - scrollState.offsetX, start.y - scrollState.offsetY)
    val scale = scrollState.screenScale
    val width = minOf(
        (scrollState.viewport.width - CodeInsightViewportMargin * 2f).coerceAtLeast(1f),
        layout.fontSize * HoverMaxWidthEm,
    )
    val multiline = info.parameters.isNotEmpty() &&
        UiTextLayouter.measureTextWidth(info.signature, layout.fontSize, layout.fontFamily) > width - layout.fontSize * 3f
    Popup(
        anchorBounds = UiRect(
            at.x,
            at.y,
            (end.x - start.x).coerceAtLeast(layout.fontSize) * scale,
            layout.fontSize * scale,
        ),
        alignment = UiPopupAlignment.BelowStart.copy(offsetY = CodeInsightPopupGap),
        id = "editable-text-field-hover-info",
        visible = visible,
        tags = listOf("ide-code-insight-popup", "ide-hover-info"),
        modifier = codeInsightPopupModifier(
            layout, scrollState.viewport, maxWidth = width,
            maxHeight = (LocalUiViewport.current.height * 0.7f).takeIf { it > 0f }?.px ?: UiLength.Auto,
        ).onPlaced(onBoundsChanged),
        dismissOnOutside = false,
    ) {
        Column(tags = listOf("ide-hover-content"), modifier = Modifier.size(UiLength.Fit, UiLength.Fit)) {
            CodeInsightText(
                text = info.signature,
                highlights = info.highlights,
                tags = listOf("ide-hover-signature"),
                multilineParameters = if (multiline) info.parameters else emptyList(),
            )
            if (!info.documentation.isNullOrBlank() || info.origin != null) {
                Box(tags = listOf("ide-hover-divider"), modifier = Modifier.size(100.percent, 1.px))
            }
            info.documentation?.takeIf(String::isNotBlank)?.let { documentation ->
                // Hovering over source code must not contact a third-party image host.
                CompositionLocalProvider(LocalMarkdownImageLoader provides remember { MarkdownImages(allowRemote = false) }) {
                    Markdown(
                        documentation,
                        tags = listOf("ide-hover-documentation"),
                        modifier = Modifier.textWrap(true),
                        onLink = { url ->
                            val destination = info.documentationLinks[url]
                            if (destination != null) onDocumentationLink?.invoke(destination)
                            else if (isSafeMarkdownLink(url)) openUrl(url)
                        },
                        isLinkAllowed = { url -> isSafeMarkdownLink(url) || (onDocumentationLink != null && url in info.documentationLinks) },
                    )
                }
            }
            info.origin?.let { HoverSourceFooter(it, info.signature, onDocumentationLink) }
        }
    }
}

@Composable
private fun CodeInsightText(
    text: String,
    highlights: List<UiCodeInsightHighlight>,
    visibleRange: IntRange = text.indices,
    activeRange: IntRange? = null,
    tags: List<String> = emptyList(),
    multilineParameters: List<IntRange> = emptyList(),
) {
    Text(tags = tags, modifier = Modifier.textWrap(true)) {
        if (multilineParameters.isNotEmpty()) {
            CodeInsightSpans(text, codeInsightSegments(text, highlights, 0 until multilineParameters.first().first))
            multilineParameters.forEachIndexed { index, range ->
                if (index != 0) {
                    val previousEnd = multilineParameters[index - 1].last + 1
                    Span(text.substring(previousEnd, range.first).trimEnd())
                }
                Span("\n    ")
                CodeInsightSpans(text, codeInsightSegments(text, highlights, range))
            }
            Span("\n")
            CodeInsightSpans(text, codeInsightSegments(text, highlights, multilineParameters.last().last + 1 until text.length))
            return@Text
        }
        val segments = codeInsightSegments(text, highlights, visibleRange, activeRange)
        val firstActive = segments.indexOfFirst(CodeInsightSegment::active)
        if (firstActive < 0) {
            CodeInsightSpans(text, segments)
        } else {
            val lastActive = segments.indexOfLast(CodeInsightSegment::active)
            CodeInsightSpans(text, segments.subList(0, firstActive))
            Text(tags = listOf("ide-active-parameter")) {
                CodeInsightSpans(text, segments.subList(firstActive, lastActive + 1))
            }
            CodeInsightSpans(text, segments.subList(lastActive + 1, segments.size))
        }
    }
}

@Composable
private fun CodeInsightSpans(text: String, segments: List<CodeInsightSegment>) {
    segments.forEach { segment ->
        Span(
            text.substring(segment.start, segment.end),
            modifier = Modifier.foreground(segment.tokenType.toUiColor()),
        )
    }
}

internal fun codeInsightSegments(
    text: String,
    highlights: List<UiCodeInsightHighlight>,
    visibleRange: IntRange = text.indices,
    activeRange: IntRange? = null,
): List<CodeInsightSegment> {
    val visibleStart = visibleRange.first.coerceIn(0, text.length)
    val visibleEnd = if (visibleRange.isEmpty()) {
        visibleStart
    } else {
        (visibleRange.last + 1).coerceIn(visibleStart, text.length)
    }
    if (visibleStart == visibleEnd) return emptyList()

    val boundaries = sortedSetOf(visibleStart, visibleEnd)
    fun addBoundaries(range: IntRange) {
        if (range.isEmpty()) return
        val start = range.first.coerceIn(visibleStart, visibleEnd)
        val end = (range.last + 1).coerceIn(visibleStart, visibleEnd)
        if (start < end) {
            boundaries += start
            boundaries += end
        }
    }
    highlights.forEach { addBoundaries(it.range) }
    activeRange?.let(::addBoundaries)

    return boundaries.zipWithNext().map { (start, end) ->
        val tokenType = highlights.lastOrNull { start in it.range }?.tokenType ?: TokenType.DEFAULT
        CodeInsightSegment(
            start = start,
            end = end,
            tokenType = tokenType,
            active = activeRange?.let { start in it } == true,
        )
    }
}

internal data class CodeInsightSegment(
    val start: Int,
    val end: Int,
    val tokenType: TokenType,
    val active: Boolean,
)

@Composable
private fun codeInsightPopupModifier(
    layout: EditableFieldLayout,
    viewport: UiRect,
    maxHeight: UiLength = UiLength.Auto,
    maxWidth: Float = (viewport.width - CodeInsightViewportMargin * 2f).coerceAtLeast(1f),
): Modifier {
    return Modifier.size(UiLength.Fit, UiLength.Fit)
        .maxSize(width = maxWidth.px, height = maxHeight)
        .clip()
        .scrollable(vertical = true, horizontal = false, hasHorizontalScrollbar = false)
        .fontSize(layout.fontSize)
        .let { base -> layout.fontFamily?.let { base.fontFamily(it) } ?: base }
}

private const val EditorHoverDelayMillis = 1_000L
private const val EditorHoverExitDelayMillis = 250L
private const val CodeInsightPopupGap = 5f
private const val CodeInsightViewportMargin = 8f
private const val CodeInsightMaxVisibleSignatures = 6
private const val HoverMaxWidthEm = 48f
private val CodeInsightDocumentation = parseColor("#A9B7C6")
