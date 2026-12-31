package ru.hollowhorizon.hollowengine.client.ui.ide.preview

/** An actual source block and its rendered counterpart, in their own scroll content coordinates. */
internal data class MarkdownScrollPoint(val sourceY: Float, val previewY: Float)

/**
 * The two panes may have very different line counts and heights. Match block starts and interpolate
 * only between them. The endpoints represent scroll limits, not the bottom of the document.
 */
internal class MarkdownScrollMap(
    points: List<MarkdownScrollPoint>,
    private val sourceLimit: Float,
    private val previewLimit: Float,
) {
    private val anchors = buildList {
        add(MarkdownScrollPoint(0f, 0f))
        for (point in points.sortedBy { it.sourceY }) {
            if (point.sourceY > last().sourceY && point.sourceY < sourceLimit &&
                point.previewY > last().previewY && point.previewY < previewLimit) add(point)
        }
        add(MarkdownScrollPoint(sourceLimit.coerceAtLeast(0f), previewLimit.coerceAtLeast(0f)))
    }

    val scrollable: Boolean get() = sourceLimit > 0f && previewLimit > 0f

    fun previewAt(sourceY: Float): Float = if (!scrollable) 0f else interpolate(sourceY, false)
    fun sourceAt(previewY: Float): Float = if (!scrollable) 0f else interpolate(previewY, true)

    private fun interpolate(value: Float, reverse: Boolean): Float {
        val x: (MarkdownScrollPoint) -> Float = if (reverse) { p -> p.previewY } else { p -> p.sourceY }
        val y: (MarkdownScrollPoint) -> Float = if (reverse) { p -> p.sourceY } else { p -> p.previewY }
        val target = value.coerceIn(0f, x(anchors.last()))
        val right = anchors.indexOfFirst { x(it) >= target }.coerceAtLeast(1)
        val a = anchors[right - 1]
        val b = anchors[right]
        return y(a) + (y(b) - y(a)) * ((target - x(a)) / (x(b) - x(a)))
    }
}
