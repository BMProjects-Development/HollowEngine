package ru.hollowhorizon.hollowengine.client.ui.widgets

import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollHandle

/** Follows caret requests across editor mounts without losing the user's scroll position. */
internal class TextFieldAutoScroll {
    private var caretRevision = 0
    private var dropOffset: Int? = null
    private var caretMovePending = false
    private var followedRevision = Int.MIN_VALUE
    private var settling = false
    private var followedViewport = UiRect.Zero
    private var followedContentWidth = Float.NaN
    private var followedContentHeight = Float.NaN
    private var alignment: CaretAlignment? = null

    fun alignNextCaret(offset: Int, screenY: Float) {
        alignment = CaretAlignment(offset, screenY)
    }

    fun follow(state: TextFieldState, layout: EditableFieldLayout, scrollState: UiScrollHandle, gutterWidth: Float) {
        val revision = state.caretVisibilityRevision
        val drop = state.dropPreview.offset
        if (drop != null || alignment?.offset != state.caret) alignment = null
        if (drop != dropOffset) {
            if (drop != null) caretMovePending = true else settling = false
            dropOffset = drop
        }
        if (caretRevision != revision) caretMovePending = true
        caretRevision = revision

        val viewport = scrollState.viewport
        if (!caretMovePending) {
            if (!settling || followedRevision != revision) return
            val unchanged =
                followedViewport == viewport && followedContentWidth == layout.naturalWidth && followedContentHeight == layout.height
            if (unchanged) {
                settling = false
                alignment = null
                return
            }
        }
        if (viewport.height <= 0f) return
        caretMovePending = false
        followedRevision = revision
        settling = true
        followedViewport = viewport
        followedContentWidth = layout.naturalWidth
        followedContentHeight = layout.height

        val caret = if (drop != null) layout.caretAt(drop)
        else layout.caretAt(state.primaryCaret.position, state.primaryCaret.inlayAffinity)
        val margin = layout.fontSize
        val caretEndX = caret.x + TextFieldCaretWidth
        val viewportWidth = (viewport.width - gutterWidth).coerceAtLeast(0f)

        val targetY = alignment?.let { placement ->
            val screenTop = scrollState.toScreen(0f, 0f).y
            val maxInset = (viewport.height - layout.lineHeight).coerceAtLeast(0f)
            val inset = ((placement.screenY - screenTop) / scrollState.screenScale)
                .coerceIn(margin.coerceAtMost(maxInset), maxInset)
            (caret.y - inset).coerceIn(0f, (layout.documentHeight - viewport.height).coerceAtLeast(0f))
        } ?: when {
            caret.y < scrollState.offsetY + margin -> (caret.y - margin).coerceAtLeast(0f)
            caret.y + layout.fontSize > scrollState.offsetY + viewport.height - margin -> caret.y + layout.fontSize + margin - viewport.height
            else -> null
        }
        val targetX = when {
            state.wrap -> null
            caret.x < scrollState.offsetX + margin -> (caret.x - margin).coerceAtLeast(0f)
            caretEndX > scrollState.offsetX + viewportWidth - margin -> caretEndX + margin - viewportWidth
            else -> null
        }
        if (targetX != null || targetY != null) scrollState.scrollTo(targetX, targetY)
    }

    private data class CaretAlignment(val offset: Int, val screenY: Float)
}
