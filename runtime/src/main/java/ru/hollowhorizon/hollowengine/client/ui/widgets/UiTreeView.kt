package ru.hollowhorizon.hollowengine.client.ui.widgets

import androidx.compose.runtime.*
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollHandle
import ru.hollowhorizon.hollowengine.client.ui.scroll.rememberScrollState
import ru.hollowhorizon.hollowengine.generated.Assets

private const val SearchIcon = Assets.Hollowengine.Textures.Gui.Icons.SEARCH_ID
private const val CloseIcon = Assets.Hollowengine.Textures.Gui.Icons.CROSS_ID

@Stable
class UiTreeFilterState(val inputId: String) {
    var query by mutableStateOf("")
    var expanded by mutableStateOf(false)
        private set

    fun open() {
        expanded = true
    }

    fun close() {
        query = ""
        expanded = false
    }
}

data class UiTreeItem<T>(
    val id: String,
    val label: String,
    val depth: Int,
    val payload: T,
    val icon: String? = null,
    val hasChildren: Boolean = false,
    val expanded: Boolean = false,
    val selected: Boolean = false,
    val tags: List<String> = emptyList(),
)

/** Asks the tree to scroll [itemId] into view; a new [revision] asks again for the same item. */
data class UiTreeReveal(val itemId: String, val revision: Int)

/**
 * For each row, whether the guide of each of its levels runs on below it: level `L` does while a
 * later row sits at depth `L + 1` before anything shallower closes that subtree.
 */
fun treeGuideContinuations(depths: List<Int>): List<BooleanArray> {
    val maxDepth = depths.maxOrNull() ?: 0
    val later = BooleanArray(maxDepth + 2)
    val result = arrayOfNulls<BooleanArray>(depths.size)
    for (index in depths.indices.reversed()) {
        val depth = depths[index]
        result[index] = BooleanArray(depth) { level -> later[level + 1] }
        later[depth] = true
        for (deeper in depth + 1 until later.size) later[deeper] = false
    }
    return result.map { it ?: BooleanArray(0) }
}

@Composable
fun <T> UiTreeView(
    items: List<UiTreeItem<T>>,
    onToggle: (UiTreeItem<T>) -> Unit,
    onSelect: (UiTreeItem<T>, UiEvent) -> Unit,
    modifier: Modifier = Modifier.size(100.percent, 100.percent),
    tags: Iterable<String> = emptyList(),
    onIconClick: ((UiTreeItem<T>) -> Unit)? = null,
    fillRowWidth: Boolean = true,
    dragItem: ((UiTreeItem<T>) -> UiDragItem?)? = null,
    onDrop: ((UiTreeItem<T>, UiDragItem) -> Boolean)? = null,
    canDrop: (UiTreeItem<T>, UiDragItem) -> Boolean = { _, _ -> true },
    filterState: UiTreeFilterState? = null,
    filterPlaceholder: String = "Filter",
    onFilterOpened: ((String) -> Unit)? = null,
    scrollState: UiScrollHandle = rememberScrollState(),
    onBackgroundClick: (() -> Unit)? = null,
    onBackgroundContextMenu: ((UiEvent) -> Unit)? = null,
    reveal: UiTreeReveal? = null,
    onRevealed: (() -> Unit)? = null,
    rowIdPrefix: String = "tree-item",
    scrollModifier: Modifier = Modifier,
    rowModifier: (@Composable (UiTreeItem<T>) -> Modifier)? = null,
    rowTail: (@Composable (UiTreeItem<T>) -> Unit)? = null,
) {
    val latestItems by rememberUpdatedState(items)
    if (reveal != null) {
        LaunchedEffect(reveal) {
            scrollToRow(scrollState, reveal.itemId) { latestItems }
            onRevealed?.invoke()
        }
    }
    val continuations = remember(items) { treeGuideContinuations(items.map { it.depth }) }
    Column(
        tags = listOf("tree-view") + tags,
        modifier = modifier.focus().onKeyInput(FilterShortcutPriority) { input ->
            if (filterState == null || input.repeat || !HollowKeys.FIND.matches(input)) {
                return@onKeyInput
            }
            filterState.open()
            input.consume()
        },
    ) {
        if (filterState?.expanded == true) {
            LaunchedEffect(filterState.inputId) {
                onFilterOpened?.invoke(filterState.inputId)
            }
            UiTreeFilter(
                state = filterState,
                placeholder = filterPlaceholder,
                onClose = filterState::close,
            )
        }
        var treeWidth by remember { mutableStateOf(0f) }
        Column(
            tags = listOf("tree-view-scroll"),
            modifier = scrollModifier.size(100.percent, 0.px).grow(1f).scrollable(state = scrollState)
                .onPlaced { treeWidth = it.width }.then(
                if (onBackgroundClick == null && onBackgroundContextMenu == null) Modifier else Modifier.input(clickable = true)
                    .onClick { event ->
                        if (event.button == GLFW.GLFW_MOUSE_BUTTON_RIGHT && onBackgroundContextMenu != null) {
                            onBackgroundContextMenu(event)
                        } else {
                            onBackgroundClick?.invoke()
                        }
                        event.consume()
                    },
            ),
        ) {
            // A long tree composes only the rows in view, with spacers standing in for the rest: rows are all one height.
            val virtual = items.size > VirtualizeFrom
            val window = if (virtual) visibleRows(scrollState, items.size) else items.indices
            if (window.first > 0) Box(modifier = Modifier.size(1.px, (window.first * TreeRowHeight).px))
            for (index in window) {
                val item = items[index]
                key(item.id) {
                    UiTreeRow(
                        item,
                        "$rowIdPrefix-${item.id}",
                        continuations[index],
                        onToggle,
                        onSelect,
                        onIconClick,
                        fillRowWidth,
                        treeWidth,
                        onDrop,
                        canDrop,
                        draggable = dragItem != null,
                        virtual = virtual,
                        tail = rowTail,
                        rowModifier = rowModifier?.invoke(item) ?: Modifier,
                    ) {
                        dragItem?.invoke(item)
                    }
                }
            }
            val after = items.size - 1 - window.last
            if (after > 0) Box(modifier = Modifier.size(1.px, (after * TreeRowHeight).px))
        }
    }
}

/** The rows of a tree of [count] that are in view of [scroll], with a few beyond each edge. */
private fun visibleRows(scroll: UiScrollHandle, count: Int): IntRange {
    val viewport = scroll.viewport.height
    if (viewport <= 0f) return 0 until minOf(count, VirtualOverscan * 4)
    val first = ((scroll.offsetY / TreeRowHeight).toInt() - VirtualOverscan).coerceIn(0, count - 1)
    val last = (((scroll.offsetY + viewport) / TreeRowHeight).toInt() + VirtualOverscan).coerceIn(first, count - 1)
    return first..last
}

private suspend fun <T> scrollToRow(scroll: UiScrollHandle, itemId: String, items: () -> List<UiTreeItem<T>>) {
    repeat(RevealLayoutFrames) {
        withFrameNanos { }
        val viewport = scroll.viewport.height
        val index = items().indexOfFirst { it.id == itemId }
        if (index < 0 || viewport <= 0f) return@repeat
        val top = index * TreeRowHeight
        val offset = scroll.offsetY
        if (top >= offset && top + TreeRowHeight <= offset + viewport) return
        scroll.animateScrollBy(deltaY = top - (viewport - TreeRowHeight) / 2f - offset)
        return
    }
}

@Composable
private fun UiTreeFilter(
    state: UiTreeFilterState,
    placeholder: String,
    onClose: () -> Unit,
) {
    Row(
        tags = listOf("tree-filter-row"),
        modifier = Modifier.dropTarget(accepts = { false }, onDrop = { _, _, _ -> false })
    ) {
        Image(SearchIcon, tags = listOf("tree-filter-icon"))
        TextField(
            value = state.query,
            placeholder = placeholder,
            onChange = { state.query = it },
            id = state.inputId,
            tags = listOf("tree-filter-input"),
            modifier = Modifier.grow(1f).onKeyInput(FilterShortcutPriority) { input ->
                if (input.key != GLFW.GLFW_KEY_ESCAPE) return@onKeyInput
                onClose()
                input.consume()
            },
        )
        IconButton(CloseIcon, tooltip = null, tags = listOf("inline", "tree-filter-close"), onClick = onClose)
    }
}

@Composable
private fun <T> UiTreeRow(
    item: UiTreeItem<T>,
    id: String,
    continues: BooleanArray,
    onToggle: (UiTreeItem<T>) -> Unit,
    onSelect: (UiTreeItem<T>, UiEvent) -> Unit,
    onIconClick: ((UiTreeItem<T>) -> Unit)?,
    fillRowWidth: Boolean,
    minWidth: Float,
    onDrop: ((UiTreeItem<T>, UiDragItem) -> Boolean)?,
    canDrop: (UiTreeItem<T>, UiDragItem) -> Boolean,
    draggable: Boolean,
    virtual: Boolean,
    tail: (@Composable (UiTreeItem<T>) -> Unit)?,
    rowModifier: Modifier,
    drag: () -> UiDragItem?,
) {
    val dragAndDrop = LocalDragAndDrop.current
    val dragSource = dragAndDrop.takeIf { draggable }
    val dropModifier = if (onDrop == null) Modifier else Modifier.dropTarget(
        id = id,
        accepts = { canDrop(item, it) },
        onDrop = { dragged, _, _ -> onDrop(item, dragged) },
    )
    val select: (UiEvent) -> Unit = { event ->
        onSelect(item, event)
        event.consume()
    }
    val width = if (fillRowWidth) 100.percent else UiLength.Auto
    val minimum = if (fillRowWidth) Modifier else Modifier.minSize(minWidth.px)
    Box(id = "$id-stack", modifier = Modifier.size(width, TreeRowHeight.px).then(minimum)) {
        Row(id = "$id-guides", modifier = Modifier.size(UiLength.Auto, TreeRowHeight.px).inputTransparent()) {
            repeat(item.depth) { level ->
                val parentLevel = level == item.depth - 1
                val opensSubtree = item.hasChildren && item.expanded
                val guide = when {
                    parentLevel && opensSubtree -> if (continues[level]) "branch" else "last"
                    parentLevel -> if (continues[level]) "line" else "end"
                    continues[level] -> "line"
                    else -> null
                }
                Box(tags = listOfNotNull("tree-indent", guide))
            }
        }
        UiTreeRowContent(
            item,
            id,
            width,
            minimum,
            onToggle,
            onIconClick,
            dragAndDrop,
            virtual,
            tail,
            rowModifier.then(if (dragSource != null) Modifier.onPress { onSelect(item, it) } else Modifier.onClick(select))
                .dragSource(dragSource, drag).then(dropModifier))
    }
}

@Composable
private fun <T> UiTreeRowContent(
    item: UiTreeItem<T>,
    id: String,
    width: UiLength,
    minimum: Modifier,
    onToggle: (UiTreeItem<T>) -> Unit,
    onIconClick: ((UiTreeItem<T>) -> Unit)?,
    dragAndDrop: UiDragAndDropState?,
    virtual: Boolean,
    tail: (@Composable (UiTreeItem<T>) -> Unit)?,
    interaction: Modifier,
) {
    Row(
        id = id,
        tags = listOfNotNull(
            "tree-item",
            "selected".takeIf { item.selected },
            "virtual".takeIf { virtual },
            if (dragAndDrop?.hoveredTargetId == id) {
                if (dragAndDrop.canDrop) "drop-target" else "drop-rejected"
            } else null
        ) + item.tags,
        modifier = Modifier.size(width, TreeRowHeight.px).then(minimum).alignItems(vertical = UiAlign.CENTER)
            .input(hoverable = true, clickable = true).cursor(UiCursorShape.HAND).then(interaction)
    ) {
        repeat(item.depth) { Box(tags = listOf("tree-indent-space")) }
        Box(
            tags = if (!item.hasChildren) listOf("tree-expander-empty") else listOf("tree-expander"),
            attributes = mapOf(
                "expanded" to if (item.expanded) "true" else "false",
            ),
            modifier = Modifier.onClick { event ->
                if (item.hasChildren) onToggle(item)
                event.consume()
            },
        )
        if (item.icon != null) {
            val iconModifier = if (onIconClick != null) {
                Modifier.input(hoverable = true, clickable = true).cursor(UiCursorShape.HAND).onClick { event ->
                        onIconClick(item)
                        event.consume()
                    }
            } else null
            Image(
                item.icon,
                tags = if (onIconClick != null) listOf("tree-icon", "tree-icon-button") else listOf("tree-icon"),
                modifier = iconModifier,
            )
        }
        Text(
            item.label,
            tags = listOf("tree-label"),
        )
        if (tail != null) {
            Box(modifier = Modifier.size(6.px, 1.px).grow(1f))
            tail.invoke(item)
        }
    }
}

private const val FilterShortcutPriority = 100
private const val TreeRowHeight = 20f

/** How many rows a tree has before it composes only those in view, and how many it keeps beyond each edge. */
private const val VirtualizeFrom = 200
private const val VirtualOverscan = 8
private const val RevealLayoutFrames = 4
