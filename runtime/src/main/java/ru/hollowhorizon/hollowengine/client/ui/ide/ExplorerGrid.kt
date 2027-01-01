package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.asset.AssetManagerLang
import ru.hollowhorizon.hollowengine.client.ui.ide.asset.AssetManagerLifecycle
import ru.hollowhorizon.hollowengine.client.ui.style.UiTextOverflow
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import kotlin.math.roundToInt

internal class ExplorerGridStates {
    private val states = mutableMapOf<String?, LazyListState>()
    operator fun get(directory: String?) = states.getOrPut(directory, ::LazyListState)
    fun clear() = states.clear()
}

private const val Gap = 4f

private fun gridColumns(width: Float, tile: Float): Int =
    if (tile == 0f) 1 else ((width + Gap) / (tile + Gap)).roundToInt().coerceAtLeast(1)

@Composable
internal fun ExplorerGrid(
    state: ExplorerController,
    directory: String?,
    catalog: ExplorerCatalog,
    zoom: Modifier,
    loading: Boolean,
) {
    val rows = catalog.contents(directory)
    val grid = remember(state, directory) { state.gridState(directory) }
    val tile = if (state.view == ExplorerView.TILES) state.tileSize else 0f
    val columns = gridColumns(grid.scroll.viewport.width, tile)
    val height = if (tile == 0f) 21f else tile + 18f
    val gap = if (tile == 0f) 0f else Gap
    val cellWidth = ((grid.scroll.viewport.width + gap) / columns - gap).coerceAtLeast(0f)
    val reveal = state.reveal
    val index = if (reveal == null) -1 else rows.indexOfFirst { it.id == reveal.itemId }
    val viewport = grid.scroll.viewport.height
    LaunchedEffect(reveal, columns, tile, index, viewport) {
        if (index >= 0 && viewport > 0f) {
            val top = index / columns * (height + gap)
            grid.scroll.scrollTo(y = (top - (viewport - height) / 2f).coerceAtLeast(0f))
            if (state.reveal == reveal) state.reveal = null
        }
    }
    if (!loading && rows.isEmpty()) {
        Box(modifier = zoom.size(100.percent, 0.px).grow(1f).alignItems(UiAlign.CENTER, UiAlign.CENTER)) {
            Text(AssetManagerLang.EMPTY_FOLDER.lang, tags = listOf("explorer-note"))
        }
        return
    }
    val revision = state.model.tree.revision + state.assets.refreshRevision +
            AssetManagerLifecycle.clientRevision + AssetManagerLifecycle.serverRevision
    LazyColumn(
        id = "explorer-content",
        modifier = zoom.size(100.percent, 0.px).grow(1f),
        tags = listOf("explorer-grid"),
        state = grid,
        gap = gap,
        overscan = 2,
    ) {
        items((rows.size + columns - 1) / columns, key = { rows[it * columns].id }) { line ->
            Row(modifier = Modifier.size(100.percent, height.px).gap(gap.px)) {
                val start = line * columns
                for (i in start until minOf(start + columns, rows.size)) {
                    val row = rows[i]
                    key(row.id) { ExplorerCell(state, row, catalog.typeOf(row), tile, cellWidth, revision) }
                }
            }
        }
    }
}

@Composable
private fun ExplorerCell(
    state: ExplorerController,
    row: ExplorerRow,
    type: String,
    tile: Float,
    width: Float,
    revision: Long,
) {
    val id = "explorer-cell-${row.id}"
    val drag = LocalDragAndDrop.current
    val input = Modifier.input(hoverable = true, clickable = true)
        .cursor(UiCursorShape.HAND)
        .onPress { state.select(row, it) }
        .dragSource(drag) { state.drag(row) }
        .dropTarget(id, accepts = { state.accepts(row, it) }, onDrop = { item, _, _ -> state.drop(row, item) })
        .explorerTooltip(row, type)
    val tags = listOfNotNull(
        "explorer-cell",
        "selected".takeIf { state.isSelected(row) },
        "drop-target".takeIf { drag?.hoveredTargetId == id && drag.canDrop },
    )
    val label = Modifier.size(100.percent, 13.px).textWrap(false).textOverflow(UiTextOverflow.DOTS).inputTransparent()
    if (tile == 0f) {
        Row(id = id, tags = tags + "explorer-list-row", modifier = input.size(100.percent, 100.percent)) {
            row.icon?.let { Image(it, tags = listOf("tree-icon"), modifier = Modifier.inputTransparent()) }
            Text(row.label, tags = listOf("explorer-label"), modifier = label.size(0.px, 13.px).grow(1f))
            Text(typeLabel(type), tags = listOf("explorer-kind"), modifier = Modifier.inputTransparent())
        }
    } else {
        Column(id = id, tags = tags + "explorer-tile", modifier = input.size(width.px, 100.percent)) {
            Box(tags = listOf("explorer-preview"), modifier = Modifier.size(100.percent, 0.px).grow(1f).inputTransparent()) {
                ExplorerThumbnail(row, type, revision, minOf(tile, width))
            }
            Text(row.label, tags = listOf("explorer-label"), modifier = label)
        }
    }
}
