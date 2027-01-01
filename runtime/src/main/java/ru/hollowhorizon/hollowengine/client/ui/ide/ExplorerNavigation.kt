package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.style.DefaultUiFontSize
import ru.hollowhorizon.hollowengine.client.ui.style.UiTextOverflow
import ru.hollowhorizon.hollowengine.client.ui.style.fontFamily
import ru.hollowhorizon.hollowengine.client.ui.style.fontSize
import ru.hollowhorizon.hollowengine.client.ui.text.UiTextLayouter
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang

private const val DividerWidth = 4f
private const val MinSidebarWidth = 82f
private const val MinContentWidth = 90f

@Composable
internal fun ExplorerSidebar(state: ExplorerController, catalog: ExplorerCatalog, zoom: Modifier) {
    val maxWidth = state.width - MinContentWidth - DividerWidth
    if (maxWidth < MinSidebarWidth) return
    val width = state.sidebarWidth.coerceIn(MinSidebarWidth, maxWidth)
    val folded = state.folded.toMap().keys
    val current = state.folder
    val items = remember(catalog, folded, current) {
        buildList {
            var hiddenBelow = Int.MAX_VALUE
            for (row in catalog.folders) {
                if (row.depth > hiddenBelow) continue
                val collapsed = row.id in folded
                hiddenBelow = if (collapsed) row.depth else Int.MAX_VALUE
                add(row.copy(expanded = row.expanded && !collapsed, selected = row.id == current))
            }
        }
    }
    val position = remember(items, current) { items.indexOfFirst { it.id == current } }
    val reveal = current?.takeIf { position >= 0 }?.let { UiTreeReveal(it, position) }
    UiTreeView(
        items = items,
        tags = listOf("explorer-sidebar"),
        rowIdPrefix = "explorer-branch",
        modifier = Modifier.size(width.px, 100.percent).clip(),
        onToggle = state::toggleBranch,
        onSelect = { row, event ->
            if (event.isLeftButton()) {
                state.enter(row)
                event.consume()
            } else state.select(row, event)
        },
        rowModifier = { Modifier.explorerTooltip(it, catalog.typeOf(it)) },
        scrollModifier = zoom,
        scrollState = state.navigationScroll,
        reveal = reveal,
        dragItem = state::drag,
        canDrop = state::accepts,
        onDrop = state::drop,
    )
    val start = remember { floatArrayOf(width) }
    Box(
        id = "explorer-divider",
        tags = listOf("explorer-divider"),
        modifier = Modifier.size(DividerWidth.px, 100.percent).input(hoverable = true, draggable = true)
            .cursor(UiCursorShape.RESIZE_HORIZONTAL)
            .onPress { start[0] = width }
            .onDrag {
                state.sidebarWidth = (start[0] + it.dragTotalX).coerceIn(MinSidebarWidth, maxWidth)
                it.consume()
            },
    )
}

private const val CrumbPadding = 3f
private const val SeparatorSize = 10f
private const val PathButtonSize = 18f

@Composable
internal fun ExplorerBreadcrumbs(state: ExplorerController, path: List<ExplorerRow>) {
    var width by remember { mutableFloatStateOf(0f) }
    var font by remember { mutableStateOf<String?>(null) }
    var size by remember { mutableFloatStateOf(DefaultUiFontSize) }
    val fullPath = path.joinToString(" / ") { it.label }
    val hidden = remember(path, width, font, size) {
        val widths = path.map { UiTextLayouter.measureTextWidth(it.label, size, font) + 2 * CrumbPadding + SeparatorSize }
        var used = widths.sum() + PathButtonSize
        var count = 0
        if (used > width) {
            used += PathButtonSize + SeparatorSize
            while (count < path.lastIndex && used > width) used -= widths[count++]
        }
        count
    }
    Row(
        id = "explorer-path",
        tags = listOf("explorer-path"),
        modifier = Modifier.size(100.percent, 23.px).clip().onResolvedStyle {
            font = it.fontFamily
            size = it.fontSize
        },
    ) {
        Row(modifier = Modifier.size(100.percent, 100.percent).onPlaced { width = it.width }.alignItems(vertical = UiAlign.CENTER)) {
            IconButton("${ExplorerIcons}explorer/home.svg", "$ExplorerLang.roots".lang,
                id = "explorer-home", modifier = Modifier.size(PathButtonSize.px, PathButtonSize.px), onClick = state::home)
            if (hidden > 0) {
                Separator()
                ExplorerMenuButton("ancestors", "explorer/more", fullPath) {
                    path.take(hidden).forEach { row -> action(row.label, row.icon) { state.enter(row) } }
                }
            }
            path.drop(hidden).forEachIndexed { index, row ->
                val current = index + hidden == path.lastIndex
                Separator()
                val bounds = if (current) Modifier.size(0.px, 100.percent).grow(1f) else Modifier.size(UiLength.Fit, 100.percent)
                Box(
                    id = "explorer-crumb-${row.id}",
                    tags = listOfNotNull("explorer-crumb", "current".takeIf { current }),
                    modifier = bounds.padding(CrumbPadding.px, 0.px).input(hoverable = true, clickable = true)
                        .cursor(UiCursorShape.HAND).tooltipOnHover(if (current) fullPath else row.label)
                        .onClick {
                            if (it.isLeftButton()) state.enter(row)
                            it.consume()
                        },
                ) {
                    Text(row.label, tags = listOf("explorer-crumb-label"),
                        modifier = Modifier.size(if (current) 100.percent else UiLength.Fit, UiLength.Fit)
                            .align(vertical = UiAlign.CENTER)
                            .textWrap(false).textOverflow(UiTextOverflow.DOTS).inputTransparent())
                }
            }
        }
    }
}

@Composable
private fun Separator() = Image(
    "${ExplorerIcons}chevron_right.svg", tags = listOf("explorer-separator"),
    modifier = Modifier.size(SeparatorSize.px, SeparatorSize.px).inputTransparent(),
)
