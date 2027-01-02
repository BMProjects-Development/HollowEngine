package ru.hollowhorizon.hollowengine.client.ui.ide.preview

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.style.UiTextOverflow
import ru.hollowhorizon.hollowengine.client.ui.widgets.IconButton
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.generated.Lang

private const val SplitterWidth = 2f
private const val MinSplit = 0.15f
private const val MaxSplit = 0.85f

/** The file's tab body in its current [HollowIdeViewMode]. */
@Composable
internal fun HollowIdeFileViewBody(
    view: HollowIdeFileView,
    id: String,
    text: @Composable () -> Unit,
    preview: @Composable () -> Unit,
) {
    val split = view.mode == HollowIdeViewMode.SPLIT
    Row(id = "$id-split", modifier = Modifier.size(100.percent, 100.percent)) {
        if (view.mode != HollowIdeViewMode.PREVIEW) {
            Box(modifier = Modifier.size(0.px, 100.percent).grow(if (split) view.split else 1f)) { text() }
        }
        if (split) SplitDivider(view, id)
        if (view.mode != HollowIdeViewMode.TEXT) {
            Box(modifier = Modifier.size(0.px, 100.percent).grow(if (split) 1f - view.split else 1f)) { preview() }
        }
    }
}

@Composable
internal fun HollowIdePreviewNavigation(view: HollowIdeFileView, id: String) {
    if (view.mode == HollowIdeViewMode.TEXT || view.crumbs.isEmpty()) return
    Row(tags = listOf("ide-preview-navigation"), modifier = Modifier.size(100.percent, UiLength.Fit).clip()) {
        view.crumbs.forEachIndexed { index, crumb ->
            if (index > 0) Box(tags = listOf("ide-preview-crumb-separator"))
            val reveal = crumb.onClick
            Row(
                id = "$id-preview-crumb-$index",
                tags = listOfNotNull("ide-preview-crumb", "link".takeIf { reveal != null }, "last".takeIf { index == view.crumbs.lastIndex }),
                modifier = if (reveal == null) Modifier else Modifier.input(hoverable = true, clickable = true)
                    .cursor(UiCursorShape.HAND).onClick { event -> reveal(); event.consume() },
            ) {
                crumb.icon?.let { Image(it, tags = listOf("ide-preview-crumb-icon")) }
                Text(crumb.label, modifier = Modifier.textWrap(false).textOverflow(UiTextOverflow.DOTS))
            }
        }
    }
}

@Composable
private fun SplitDivider(view: HollowIdeFileView, id: String) {
    val dragStart = remember(view) { floatArrayOf(view.split) }
    Box(
        id = "$id-split-divider",
        tags = listOf("ide-preview-divider"),
        modifier = Modifier.size(SplitterWidth.px, 100.percent).input(hoverable = true, draggable = true)
            .cursor(UiCursorShape.RESIZE_HORIZONTAL).onPress { dragStart[0] = view.split }.onDrag { event ->
                val width = event.parentWidth - SplitterWidth
                if (width > 0f) view.split = (dragStart[0] + event.dragTotalX / width).coerceIn(MinSplit, MaxSplit)
                event.consume()
            },
    )
}

/**
 * The mode buttons at the right end of the tab bar, as in IDEA: the text, the split, then a button per preview. While
 * split, picking another preview puts it beside the text, and picking the one there opens it alone.
 */
@Composable
internal fun HollowIdeViewModeSwitch(view: HollowIdeFileView, id: String) {
    Row(tags = listOf("ide-view-modes"), modifier = Modifier.alignItems(vertical = UiAlign.CENTER)) {
        listOf(HollowIdeViewMode.TEXT, HollowIdeViewMode.SPLIT).forEach { mode ->
            IconButton(
                mode.icon,
                mode.tooltip.lang,
                id = "$id-view-${mode.name.lowercase()}",
                active = view.mode == mode,
                tags = listOf("ide-view-mode"),
            ) { view.mode = mode }
        }
        view.previews.forEach { preview ->
            IconButton(
                preview.icon,
                preview.title.lang,
                id = "$id-view-${preview.id}",
                active = view.preview == preview && (view.mode == HollowIdeViewMode.PREVIEW ||
                    view.mode == HollowIdeViewMode.SPLIT && view.previews.size > 1),
                tags = listOf("ide-view-mode"),
            ) {
                val swap = view.mode == HollowIdeViewMode.SPLIT && view.preview != preview
                view.preview = preview
                if (!swap) view.mode = HollowIdeViewMode.PREVIEW
            }
        }
    }
}

/** What a preview shows while the text does not read, instead of editing over it. */
@Composable
fun HollowIdePreviewError(error: Throwable?) {
    Column(tags = listOf("ide-preview-error")) {
        Text(Lang.Hollowengine.Gui.Ide.Preview.UNREADABLE.lang, tags = listOf("ide-preview-error-title"))
        error?.let { Text(it.message ?: it.javaClass.simpleName, tags = listOf("ide-preview-error-message")) }
    }
}
