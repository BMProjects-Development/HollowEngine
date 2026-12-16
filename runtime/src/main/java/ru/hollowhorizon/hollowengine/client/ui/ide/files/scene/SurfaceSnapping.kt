package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import kotlin.math.abs

internal data class GuideSpan(val start: Float, val end: Float) {
    val center get() = (start + end) / 2f
    fun overlaps(other: GuideSpan) = start < other.end && end > other.start

    /** Zero translates the whole interval. A sign selects the edge being resized. */
    fun moved(delta: Float, edge: Int) = GuideSpan(
        if (edge > 0) start else start + delta, if (edge < 0) end else end + delta,
    )
}

internal data class AxisSnap(
    val delta: Float,
    val line: Float? = null,
    val gaps: List<GuideSpan> = emptyList(),
    val cross: Float = 0f,
)

/** Project once at pointer down. Both axes use the same nearest-neighbor and spacing rules. */
internal class SurfaceSnapAxis(parent: UiRect, item: UiRect, siblings: List<UiRect>, horizontal: Boolean) {
    private fun UiRect.span(x: Boolean) = if (x) GuideSpan(this.x, this.x + width) else GuideSpan(y, y + height)
    private val bounds = parent.span(horizontal)
    private val subject = item.span(horizontal)
    private val across = item.span(!horizontal)
    private val neighbors = siblings.map { it.span(horizontal) to it.span(!horizontal) }
    private val lines = (listOf(bounds) + neighbors.map { it.first }).flatMap { listOf(it.start, it.center, it.end) }

    fun snap(
        delta: Float, crossDelta: Float, edge: Int, crossEdge: Int, tolerance: Float, handle: Float? = null,
    ): AxisSnap {
        var best = tolerance
        var result = AxisSnap(delta)
        val box = subject.moved(delta, edge)
        val row = across.moved(crossDelta, crossEdge)
        fun align(point: Float) {
            for (line in lines) {
                val correction = line - point
                if (abs(correction) < best) {
                    best = abs(correction)
                    result = AxisSnap(delta + correction, line)
                }
            }
        }
        if (handle != null) {
            align(handle + delta)
            if (abs(handle - (if (edge < 0) subject.start else subject.end)) > 0.001f) return result
        } else {
            if (edge <= 0) align(box.start)
            if (edge == 0) align(box.center)
            if (edge >= 0) align(box.end)
        }
        if (box.start >= box.end || row.start >= row.end) return result

        fun spacing(correction: Float, first: GuideSpan, second: GuideSpan) {
            if (abs(correction) > best || abs(correction) >= tolerance) return
            val adjusted = box.moved(correction, edge)
            if (first.end <= first.start || second.end <= second.start || adjusted.start >= adjusted.end) return
            best = abs(correction)
            result = AxisSnap(delta + correction, gaps = listOf(first, second), cross = row.center)
        }

        fun between(left: Float, right: Float) {
            val correction = (left + right - box.start - box.end) / (if (edge == 0) 2f else 1f)
            val centered = box.moved(correction, edge)
            spacing(correction, GuideSpan(left, centered.start), GuideSpan(centered.end, right))
        }
        if (edge != 0) between(bounds.start, bounds.end)

        var left: GuideSpan? = null
        var right: GuideSpan? = null
        for ((interval, band) in neighbors) {
            if (!row.overlaps(band)) continue
            if (interval.end <= box.start && (left == null || interval.end > left.end)) left = interval
            if (interval.start >= box.end && (right == null || interval.start < right.start)) right = interval
        }
        if (left != null && right != null) between(left.end, right.start)
        var previous: GuideSpan? = null
        var following: GuideSpan? = null
        for ((interval, band) in neighbors) {
            if (!row.overlaps(band)) continue
            if (edge <= 0 && left != null && interval.end <= left.start &&
                (previous == null || interval.end > previous.end)) previous = interval
            if (edge >= 0 && right != null && interval.start >= right.end &&
                (following == null || interval.start < following.start)) following = interval
        }
        if (previous != null && left != null) {
            val start = left.end + (left.start - previous.end)
            spacing(start - box.start, GuideSpan(previous.end, left.start), GuideSpan(left.end, start))
        }
        if (following != null && right != null) {
            val end = right.start - (following.start - right.end)
            spacing(end - box.end, GuideSpan(end, right.start), GuideSpan(right.end, following.start))
        }
        return result
    }
}
