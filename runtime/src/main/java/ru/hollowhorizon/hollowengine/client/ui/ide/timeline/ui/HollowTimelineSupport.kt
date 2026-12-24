package ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui

import ru.hollowhorizon.hollowengine.client.ui.UiColor
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollHandle
import ru.hollowhorizon.hollowengine.client.ui.shape.GenericShape
import ru.hollowhorizon.hollowengine.client.ui.shape.Shape
import ru.hollowhorizon.hollowengine.common.utils.Color
import kotlin.math.*

internal const val TimelineRulerHeight = 22f

internal const val TimelineGroupRowHeight = 17f
internal const val TimelinePropertyRowHeight = 16f
internal const val TimelineChannelRowHeight = 14f

/** The height of one row of segments within a lane; overlapping segments add rows. */
internal const val TimelineSegmentRowHeight = 32f
internal const val TimelineKeyframeSize = 10f

internal val SegmentLane.levelHeight get() = when {
    markers -> TimelinePropertyRowHeight
    compact -> 21f
    else -> TimelineSegmentRowHeight
}
internal const val TimelineLeftPadding = 40f
internal const val CurveValueGutter = 40f
internal const val TimelineMinContentWidth = 600f
internal const val TimelineMaxZoom = 500f
internal const val TimelineMinZoom = 10f
internal const val TimelineMinHeaderWidth = 232f
internal const val TimelineMaxHeaderWidth = 480f
private const val TimelineAutoPanEdge = 48f
internal const val TimelineScrollbarClearance = 12f
internal const val TimelineCullMargin = 120f
private const val RowVirtualOverscan = 96f
private const val DefaultVirtualViewportHeight = 600f

/** Adjacent diamonds share the hit area at their midpoint, even when their drawings overlap. */
internal fun keyHitWidth(gap: Float?, pixels: Float): Float =
    if (gap == null) TimelineKeyframeSize / 2f else (gap * pixels * 0.5f).coerceIn(0f, TimelineKeyframeSize / 2f)

internal val TimelineDiamondShape: Shape = GenericShape { size ->
    moveTo(size.width * 0.5f, 0f)
    lineTo(size.width, size.height * 0.5f)
    lineTo(size.width * 0.5f, size.height)
    lineTo(0f, size.height * 0.5f)
    close()
}

internal val PlayheadHeadShape: Shape = GenericShape { size ->
    moveTo(0f, 0f)
    lineTo(size.width, 0f)
    lineTo(size.width, size.height * 0.55f)
    lineTo(size.width * 0.5f, size.height)
    lineTo(0f, size.height * 0.55f)
    close()
}

internal enum class TimelineRowKind {
    GROUP, PROPERTY, CHANNEL, SEGMENTS,
}

internal data class TimelineRow(
    val id: String,
    val label: String,
    val depth: Int,
    val y: Float,
    val height: Float,
    val kind: TimelineRowKind,
    val group: TrackGroup? = null,
    val property: AnimProperty<*>? = null,
    val curve: ChannelCurve? = null,
    val lane: SegmentLane? = null,
    val levels: Map<TimelineSegment, Int> = emptyMap(),
    val locked: Boolean = false,
    val readOnly: Boolean = false,
    val visible: Boolean = true,
    val color: Color? = null,
    val selected: Boolean = false,
    val pinned: Boolean = false,
    val related: Boolean = false,
    val groupCurves: List<ChannelCurve> = emptyList(),
) {
    val curves: List<ChannelCurve>
        get() = when {
            lane != null -> emptyList()
            curve != null -> listOf(curve)
            property != null -> property.curves
            group != null -> groupCurves
            else -> emptyList()
        }
}

internal fun timelineRows(
    controller: TimelineController,
    curveEditorOnly: Boolean = false,
    readOnly: Boolean = false,
): List<TimelineRow> {
    val rows = mutableListOf<TimelineRow>()
    var y = TimelineRulerHeight
    val shown = TimelineTracks(controller, curveEditorOnly)

    fun appendLane(
        lane: SegmentLane, depth: Int, locked: Boolean, visible: Boolean,
        prefix: String = "", selected: Boolean = false, related: Boolean = false,
    ) {
        if (lane !in shown.lanes) return
        val levels = lane.levels()
        val count = (levels.values.maxOrNull() ?: 0) + if (lane.isRearranging) 2 else 1
        val height = count * lane.levelHeight
        rows += TimelineRow(
            id = "timeline-lane-${System.identityHashCode(lane)}",
            label = prefix + lane.nameState,
            selected = selected,
            related = related,
            depth = depth,
            y = y,
            height = height,
            kind = TimelineRowKind.SEGMENTS,
            lane = lane,
            levels = levels,
            locked = locked,
            visible = visible,
            pinned = lane.isPinned,
        )
        y += height
    }

    controller.lanes.sortedByDescending { it.isPinned }.forEach {
        appendLane(it, 0, locked = readOnly, visible = true)
    }

    fun appendGroup(
        group: TrackGroup, depth: Int, parentLocked: Boolean, parentVisible: Boolean,
        prefix: String = "", parentSelected: Boolean = false, parentRelated: Boolean = false,
    ) {
        if (group !in shown.groups) return
        val locked = parentLocked || group.isLocked
        val visible = parentVisible && group.isVisible
        val selected = parentSelected || group.isSelected
        val related = parentRelated || group.belongsToSelection
        val folded = group.isCollapsed && controller.trackSearchQuery.isBlank()
        val path = prefix + group.nameState
        val lanes = group.lanes.filter { it in shown.lanes }.sortedByDescending { it.isPinned }
        val children = group.children.filter { it in shown.groups }.sortedByDescending { it.hasPinnedContent }
        val properties = group.properties.sortedByDescending { it.isPinned }
        val count = lanes.size + children.size + properties.sumOf { p -> p.curves.count { it in shown.curves } }
        // Keep controls for a group whose state cannot be changed through its only child.
        val merge = count == 1 && !folded && !group.isPinned && !group.isLocked && group.isVisible
        if (!merge) {
            rows += TimelineRow(
                id = "timeline-group-${System.identityHashCode(group)}",
                label = path, depth = depth, y = y, height = TimelineGroupRowHeight,
                kind = TimelineRowKind.GROUP, group = group, selected = selected, related = related,
                locked = locked, visible = visible, pinned = group.isPinned, readOnly = readOnly,
                groupCurves = group.summaryCurves(shown, readOnly || curveEditorOnly),
            )
            y += TimelineGroupRowHeight
            if (folded) return
        }
        val childDepth = if (merge) depth else depth + 1
        val childPrefix = if (merge) "$path / " else ""
        for (lane in lanes) appendLane(lane, childDepth, locked, visible, childPrefix, merge && selected, merge && related)
        for (child in children) appendGroup(child, childDepth, locked, visible, childPrefix, merge && selected, merge && related)
        for (property in properties) {
            val single = property.curves.size == 1
            for (curve in property.curves) {
                if (curve !in shown.curves) continue
                val field = property.nameState
                val redundant = merge && (field.equals(group.nameState, true) || field.equals(group.sourceName, true))
                val label = if (redundant) path else childPrefix + field
                rows += TimelineRow(
                    id = if (single) "timeline-property-${System.identityHashCode(property)}"
                        else "timeline-channel-${System.identityHashCode(curve)}",
                    label = if (single) label else "$label ${curve.name}",
                    depth = childDepth, y = y, height = if (single) TimelinePropertyRowHeight else TimelineChannelRowHeight,
                    kind = if (single) TimelineRowKind.PROPERTY else TimelineRowKind.CHANNEL,
                    property = property, curve = curve, locked = locked || property.isLocked, readOnly = readOnly,
                    visible = visible && property.isVisible && curve.isVisible, color = curve.color,
                    selected = selected, related = related, pinned = property.isPinned,
                )
                y += if (single) TimelinePropertyRowHeight else TimelineChannelRowHeight
            }
        }
    }

    controller.groups.sortedByDescending { it.hasPinnedContent }.forEach {
        appendGroup(it, 0, parentLocked = readOnly, parentVisible = true)
    }
    return rows
}

internal fun visibleKeys(row: TimelineRow, from: Float, to: Float): List<Keyframe> {
    val curve = row.curve ?: return emptyList()
    return curve.keyframes.filter { it.time in from..to }
}

internal fun visibleRows(
    rows: List<TimelineRow>,
    scrollY: Float,
    viewportHeight: Float,
    overscan: Float = RowVirtualOverscan,
): List<TimelineRow> {
    if (rows.isEmpty()) return emptyList()
    val effectiveHeight = if (viewportHeight > 0f) viewportHeight else DefaultVirtualViewportHeight
    val minY = (scrollY - overscan).coerceAtLeast(0f)
    val maxY = scrollY + effectiveHeight + overscan

    var lo = 0
    var hi = rows.size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        val r = rows[mid]
        val bottom = (r.y - TimelineRulerHeight) + r.height
        if (bottom < minY) lo = mid + 1 else hi = mid
    }
    if (lo >= rows.size) return emptyList()

    val result = ArrayList<TimelineRow>(24)
    for (i in lo until rows.size) {
        val r = rows[i]
        val top = r.y - TimelineRulerHeight
        if (top > maxY) break
        result += r
    }
    return result
}

/** Where [time] is across the lanes' content, at [pxPerSec] pixels a second, measured from [TimelineController.viewStart]. */
internal fun TimelineController.timeX(time: Float, pxPerSec: Float = pixelsPerSecond): Float =
    TimelineLeftPadding + (time - viewStart) * pxPerSec

/** The time at [x] across the lanes' content: [timeX] the other way. */
internal fun TimelineController.timeAtX(x: Float, pxPerSec: Float = pixelsPerSecond): Float =
    viewStart + (x - TimelineLeftPadding) / pxPerSec

/**
 * Linear, content-anchored width of the horizontal scroll track: covers the work area, the furthest key/segment,
 * and the playhead plus a fixed comfortable tail, independent of `scroll.offsetX` so scrollbar dragging moves
 * at a constant linear speed.
 */
internal fun TimelineController.timelineContentWidth(viewportWidth: Float): Float {
    val furthestContent = maxOf(workAreaEnd, timelineMaxKeyTime(this), currentTime)
    val tailSeconds = maxOf(ContentTail, furthestContent * 0.25f)
    return maxOf(
        TimelineMinContentWidth,
        viewportWidth,
        timeX(furthestContent + tailSeconds),
    )
}

/** Minimum seconds of breathing room after the end of the animation content. */
private const val ContentTail = 4f

/** The time at [localX] across the lanes where the playhead can go: snapped, and inside the work area. */
internal fun TimelineController.timelineTimeAt(localX: Float, pxPerSec: Float): Float =
    snapTimelineTime(timeAtX(localX, pxPerSec)).coerceIn(0f, workAreaEnd)

internal fun snapTimelineTime(time: Float): Float = TimelineSnap.snap(time)

internal fun timelineTimeDelta(deltaX: Float, pixelsPerSecond: Float): Float {
    return deltaX / pixelsPerSecond.coerceAtLeast(1f)
}

internal fun TimelineController.visibleTimeRange(
    scrollX: Float,
    viewportWidth: Float,
    pixelsPerSecond: Float,
): ClosedFloatingPointRange<Float> {
    val width = viewportWidth.takeIf { it > 0f } ?: UnmeasuredViewWidth
    val start = timeAtX(scrollX - TimelineCullMargin, pixelsPerSecond)
    val end = timeAtX(scrollX + width + TimelineCullMargin, pixelsPerSecond)
    return start..max(start, end)
}

private const val UnmeasuredViewWidth = 2000f

internal fun curveValueToY(value: Float, center: Float, span: Float, height: Float): Float {
    if (span <= 0f || height <= 0f) return height * 0.5f
    return height * 0.5f - (value - center) * (height / span)
}

internal fun curveYToValue(y: Float, center: Float, span: Float, height: Float): Float {
    if (span <= 0f || height <= 0f) return center
    return center + (height * 0.5f - y) * (span / height)
}

internal fun curvePixelsPerValue(span: Float, height: Float): Float {
    if (span <= 0f) return 1f
    return height / span
}

internal fun curveValueStep(span: Float): Float {
    if (span <= 0f) return 1f
    val rough = span / 6f
    val magnitude = 10f.pow(floor(log10(rough)))
    val normalized = rough / magnitude
    val step = when {
        normalized < 1.5f -> 1f
        normalized < 3.5f -> 2f
        normalized < 7.5f -> 5f
        else -> 10f
    }
    return step * magnitude
}

internal fun autoPanToContentX(scroll: UiScrollHandle, viewport: UiRect, contentX: Float) {
    if (viewport.width <= 0f) return
    val edge = min(TimelineAutoPanEdge, viewport.width * 0.25f)
    val visibleStart = scroll.offsetX
    val visibleEnd = visibleStart + viewport.width
    val target = when {
        contentX < visibleStart + edge -> contentX - edge
        contentX > visibleEnd - edge -> contentX - viewport.width + edge
        else -> return
    }
    if (abs(target - scroll.offsetX) > 0.5f) scroll.scrollTo(x = target.coerceAtLeast(0f))
}

internal fun timelineMaxKeyTime(controller: TimelineController): Float {
    val maxKey = controller.allCurves().flatMap { it.keyframes }.maxOfOrNull { it.time } ?: 0f
    val maxSegment =
        (controller.lanes + controller.groups.flatMap { it.allLanes() }).flatMap { it.segments }.maxOfOrNull { it.end }
            ?: 0f
    return max(maxKey, maxSegment)
}

internal fun timelineMinKeyTime(controller: TimelineController): Float =
    controller.allCurves().flatMap { it.keyframes }.minOfOrNull { it.time } ?: 0f

internal fun Color.toUiColor(alphaMultiplier: Float = 1f): UiColor {
    return UiColor(r, g, b, (a * alphaMultiplier).coerceIn(0f, 1f))
}

internal fun UiColor.withAlpha(multiplier: Float) = UiColor(red, green, blue, (alpha * multiplier).coerceIn(0f, 1f))

/**
 * What the lanes, keys and curves are drawn with: the IDE palette of docking.hss, so the timeline
 * reads as part of the IDE. The chrome around them takes the same colors from timeline.hss.
 */
object TimelineColors {
    val Background = UiColor(0.110f, 0.118f, 0.133f, 1f)
    val Panel = UiColor(0.110f, 0.118f, 0.133f, 1f)
    val Row = UiColor(0.118f, 0.125f, 0.141f, 1f)
    val Group = UiColor(0.129f, 0.137f, 0.157f, 1f)
    val Muted = UiColor(0.561f, 0.608f, 0.678f, 1f)
    val Text = UiColor(0.769f, 0.796f, 0.855f, 1f)
    val Accent = UiColor(0.431f, 0.608f, 0.863f, 1f)
    val Blue = UiColor(0.682f, 0.722f, 0.792f, 1f)
    val Border = UiColor(0.149f, 0.157f, 0.180f, 1f)
    val Recording = UiColor(0.878f, 0.478f, 0.478f, 1f)
    val Grid = UiColor(0.176f, 0.188f, 0.216f, 1f)
    val Handle = UiColor(0.72f, 0.74f, 0.8f, 1f)
}

/** The playhead turns red while auto-keying is on, so it is clear that edits land on it as keys. */
internal val TimelineController.playheadColor: UiColor
    get() = if (isRecording) TimelineColors.Recording else TimelineColors.Accent

/** How close, in pixels, the playhead comes to a key or the edge of a segment before it sticks there. */
private const val PlayheadMagnetPixels = 6f

/**
 * [time] moved onto the nearest key of a listed track, or edge of a segment, within a few pixels, so a key can be
 * changed in place by recording over it; the free-move key lets the playhead go anywhere.
 */
internal fun TimelineController.snapPlayhead(time: Float, pxPerSec: Float): Float {
    if (TimelineSnap.isFree) return time
    val reach = PlayheadMagnetPixels / pxPerSec
    return TimelineTracks(this).times().minByOrNull { abs(it - time) }?.takeIf { abs(it - time) <= reach } ?: time
}
