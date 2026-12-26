package ru.hollowhorizon.hollowengine.client.ui.ide.preview

import androidx.compose.runtime.*
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.SyntaxPalette
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollHandle
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import ru.hollowhorizon.hollowengine.common.ui.text.*
import ru.hollowhorizon.hollowengine.common.utils.openUrl
import java.net.URI
import kotlin.math.abs

internal fun String.isMarkdownFile(): Boolean = endsWith(".md", ignoreCase = true) || endsWith(".markdown", ignoreCase = true)

internal val markdownFilePreview = HollowIdeFilePreview(
    id = "markdown",
    matcher = String::isMarkdownFile,
    content = { context -> MarkdownPreview(context) },
)

@Composable
private fun MarkdownPreview(context: HollowIdePreviewContext) {
    val file = context.file
    val images = remember(file, file.projectPath, file.projectRevision) {
        val assets = file.projectPath.startsWith(AssetPrefix)
        val base = file.projectPath.removePrefix(AssetPrefix)
        MarkdownImages(projectFile = { source ->
            val path = markdownProjectImagePath(base, source) ?: return@MarkdownImages null
            if (assets) EngineAssets.locationOfProjectPath(path)?.let(::readMarkdownAsset)
            else file.readProjectFile(path, MarkdownImageByteLimit)
        })
    }
    CompositionLocalProvider(LocalMarkdownImageLoader provides images) {
        MarkdownDocumentPreview(
            context.text, context.state(::UiScrollHandle), context.sourceEditor,
            synchronize = context.view.mode == HollowIdeViewMode.SPLIT, onLink = ::openUrl,
        )
    }
}

private const val AssetPrefix = "resource://client/"

internal fun markdownProjectImagePath(document: String, source: String): String? {
    val uri = runCatching { URI(source.replace(" ", "%20")) }.getOrNull() ?: return null
    val path = uri.path ?: return null
    if (uri.isAbsolute || uri.rawAuthority != null || path.isBlank() || path.startsWith('/') ||
        path.any { it == '\\' || it == ':' || it.isISOControl() } || ':' in document) return null
    val parts = document.substringBeforeLast('/', "").split('/').filter(String::isNotBlank).toMutableList()
    for (part in path.split('/')) when (part) {
        "", "." -> Unit
        ".." -> if (parts.removeLastOrNull() == null) return null
        else -> parts.add(part)
    }
    return parts.joinToString("/").ifBlank { null }
}

@Composable
internal fun MarkdownDocumentPreview(
    text: String,
    previewScroll: UiScrollHandle,
    source: TextFieldState?,
    synchronize: Boolean,
    onLink: (String) -> Unit = {},
) {
    val document = remember(text) { MarkdownDocuments.parse(text) }
    val positions = remember { mutableStateMapOf<MarkdownRange, Float>() }
    val ranges = remember(document) { document.blocks.mapTo(HashSet()) { it.range } }
    SideEffect { positions.keys.retainAll(ranges) }
    val pointer = rememberUpdatedState(LocalPointer.current)

    LaunchedEffect(synchronize, document, source, previewScroll) {
        if (!synchronize || source == null) return@LaunchedEffect
        val sourceScroll = source.scroll
        var previousSource: Float? = null
        var previousPreview: Float? = null
        snapshotFlow {
            val layout = source.scrollLayout
            val points = if (layout == null) emptyList() else positions.filterKeys { it in ranges }.map { (range, y) ->
                MarkdownScrollPoint(layout.documentYAtOffset(range.start), y - previewScroll.viewport.y)
            }
            MarkdownScrollSnapshot(sourceScroll.offsetY, previewScroll.offsetY,
                sourceScroll.range.y, previewScroll.range.y, points)
        }.collect { snapshot ->
            val map = MarkdownScrollMap(snapshot.points, snapshot.sourceLimit, snapshot.previewLimit)
            if (snapshot.points.isEmpty() || !map.scrollable) return@collect
            val sourceMoved = previousSource == null || previousSource != snapshot.sourceY
            val previewMoved = previousPreview != null && previousPreview != snapshot.previewY
            val fromPreview = previewMoved && (!sourceMoved || pointer.value.let { previewScroll.viewport.contains(it.x, it.y) })
            if (fromPreview) {
                val y = map.sourceAt(snapshot.previewY)
                if (abs(y - sourceScroll.offsetY) > 0.5f) sourceScroll.jumpTo(y = y)
            } else {
                val y = map.previewAt(snapshot.sourceY)
                if (abs(y - previewScroll.offsetY) > 0.5f) previewScroll.jumpTo(y = y)
            }
            previousSource = sourceScroll.offsetY
            previousPreview = previewScroll.offsetY
        }
    }
    Column(tags = listOf("markdown-file"), modifier = Modifier.style(MarkdownStyle).size(100.percent, 100.percent).clip()
        .scrollable(vertical = true, horizontal = false, state = previewScroll)) {
        Markdown(document, modifier = Modifier.size(100.percent, UiLength.Fit),
            onLink = onLink, isLinkAllowed = ::isSafeMarkdownLink, onBlockPlaced = { range, rect ->
            val y = rect.y + previewScroll.offsetY
            if (positions[range]?.let { abs(it - y) > 0.5f } != false) positions[range] = y
        })
    }
}

private data class MarkdownScrollSnapshot(
    val sourceY: Float,
    val previewY: Float,
    val sourceLimit: Float,
    val previewLimit: Float,
    val points: List<MarkdownScrollPoint>,
)

internal val MarkdownSyntaxHighlighter = UiSyntaxHighlighter { text ->
    val styles = MarkdownTokenKind.entries.associateWith { kind ->
        val color = SyntaxPalette["markdown-source-${kind.name.lowercase()}"]
        UiInlineStyle().withColor(UiColor(color.r, color.g, color.b, color.a))
    }
    MarkdownDocuments.parse(text).tokens.map { token ->
        UiTextHighlight(token.range.start, token.range.end, styles.getValue(token.kind))
    }
}

/** Source formatting is a single editor-history operation; it never serializes the AST. */
internal fun TextFieldState.markdownFormat(input: UiKeyInput): Boolean {
    if (!input.command || input.alt || input.shift || input.repeat || readOnly || caretRanges.size != 1) return false
    val delimiter = when (input.key) {
        GLFW.GLFW_KEY_B -> "**"
        GLFW.GLFW_KEY_I -> "*"
        else -> return false
    }
    val selection = primaryCaret
    val edit = formatMarkdownSelection(text, selection.selectionStart, selection.selectionEnd, delimiter) ?: return false
    return applyEdit(
        edit.source,
        listOf(if (edit.start == edit.end) UiTextCaret(edit.end) else UiTextCaret(edit.end, edit.start)),
    )
}
