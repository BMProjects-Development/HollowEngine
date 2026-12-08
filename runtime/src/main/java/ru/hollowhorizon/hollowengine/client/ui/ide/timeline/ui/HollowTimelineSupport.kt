package ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui

import ru.hollowhorizon.hollowengine.client.ui.UiColor
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollHandle
import ru.hollowhorizon.hollowengine.client.ui.shape.GenericShape
import ru.hollowhorizon.hollowengine.client.ui.shape.Shape
import ru.hollowhorizon.hollowengine.common.utils.Color
import kotlin.math.*

internal const val TimelineRulerHeight = 18f

internal const val TimelineGroupRowHeight = 17f
internal const val TimelinePropertyRowHeight = 16f
internal const val TimelineChannelRowHeight = 14f

/** The height of one row of segments within a lane; overlapping segments add rows. */
internal const val TimelineSegmentRowHeight = 32f
internal const val TimelineLeftPadding = 40f
internal const val CurveValueGutter = 40f
internal const val TimelineMinContentWidth = 600f
internal const val TimelineMaxZoom = 500f
internal const val TimelineMinZoom = 10f
internal const val TimelineMinHeaderWidth = 120f
internal const val TimelineMaxHeaderWidth = 480f
private const val TimelineAutoPanEdge = 48f
internal const val TimelineScrollbarClearance = 12f
internal const val TimelineCullMargin = 120f
private const val RowVirtualOverscan = 96f
private const val DefaultVirtualViewportHeight = 600f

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
    val locked: Boolean = false,
    val visible: Boolean = true,
    val color: Color? = null,
    val selected: Boolean = false,
    val pinned: Boolean = false,
) {
    val curves: List<ChannelCurve>
        get() = when {
            lane != null -> emptyList()
            curve != null -> listOf(curve)
            property != null -> property.curves
            group != null -> group.allProperties().flatMap { it.curves }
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
    val query = controller.trackSearchQuery.trim()

    fun matchesText(text: String): Boolean = query.isEmpty() || text.contains(query, ignoreCase = true)

    fun laneMatches(lane: SegmentLane, parentMatched: Boolean): Boolean =
        lane.isPinned || parentMatched || matchesText(lane.nameState) || lane.segments.any { matchesText(it.label) }

    fun propertyMatches(property: AnimProperty<*>, parentMatched: Boolean): Boolean =
        property.isPinned || parentMatched || matchesText(property.nameState) || property.curves.any { matchesText("${property.nameState} ${it.name}") }

    fun groupMatches(group: TrackGroup, parentMatched: Boolean): Boolean {
        val selfMatched = parentMatched || group.isPinned || matchesText(group.nameState)
        if (group.hasPinnedContent) return true
        if (!group.hasListedContent) return false
        if (query.isEmpty()) return true
        return (group.isListed && selfMatched) || group.lanes.any {
            it.isShown && laneMatches(
                it,
                selfMatched
            )
        } || group.properties.any {
            (it.isListed || it.isPinned) && propertyMatches(
                it,
                selfMatched
            )
        } || group.children.any { groupMatches(it, selfMatched) }
    }

    fun appendLane(lane: SegmentLane, depth: Int, locked: Boolean, visible: Boolean, parentMatched: Boolean = false) {
        if (curveEditorOnly || !lane.isShown || !laneMatches(lane, parentMatched)) return
        val height = lane.rowCount * TimelineSegmentRowHeight
        rows += TimelineRow(
            id = "timeline-lane-${System.identityHashCode(lane)}",
            label = lane.nameState,
            depth = depth,
            y = y,
            height = height,
            kind = TimelineRowKind.SEGMENTS,
            lane = lane,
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
        group: TrackGroup,
        depth: Int,
        parentLocked: Boolean,
        parentVisible: Boolean,
        parentMatched: Boolean = false,
        parentPinned: Boolean = false,
    ) {
        if (!group.hasListedContent || !groupMatches(group, parentMatched)) return
        if (curveEditorOnly && group.allProperties().none { property ->
                property.channels.any { it.supportsCurveEditor }
            }) return
        val locked = parentLocked || group.isLocked
        val visible = parentVisible && group.isVisible
        val selfMatched = parentMatched || group.isPinned || matchesText(group.nameState)
        val effectiveGroupPinned = parentPinned || group.isPinned
        rows += TimelineRow(
            id = "timeline-group-${System.identityHashCode(group)}",
            label = group.nameState,
            depth = depth,
            y = y,
            height = TimelineGroupRowHeight,
            kind = TimelineRowKind.GROUP,
            group = group,
            selected = group.isSelected,
            locked = locked,
            visible = visible,
            pinned = group.isPinned,
        )
        y += TimelineGroupRowHeight
        if (group.isCollapsed) return

        group.lanes.sortedByDescending { it.isPinned }
            .forEach { appendLane(it, depth + 1, locked, visible, selfMatched) }
        group.children.sortedByDescending { it.hasPinnedContent }.forEach {
            appendGroup(it, depth + 1, locked, visible, selfMatched, effectiveGroupPinned)
        }
        group.properties.sortedByDescending { it.isPinned }.forEach { property ->
            if (!property.isListed && !property.isPinned && !effectiveGroupPinned) return@forEach
            if (!propertyMatches(property, selfMatched)) return@forEach
            if (curveEditorOnly && property.channels.none { it.supportsCurveEditor }) return@forEach
            val propertyVisible = visible && property.isVisible
            val propertyLocked = locked || property.isLocked

            val singleCurve = property.curves.singleOrNull()
            if (singleCurve != null) {
                rows += TimelineRow(
                    id = "timeline-property-${System.identityHashCode(property)}",
                    label = property.nameState,
                    depth = depth + 1,
                    y = y,
                    height = TimelinePropertyRowHeight,
                    kind = TimelineRowKind.PROPERTY,
                    property = property,
                    curve = singleCurve,
                    locked = propertyLocked,
                    visible = propertyVisible && singleCurve.isVisible,
                    color = singleCurve.color,
                    selected = group.isSelected,
                    pinned = property.isPinned,
                )
                y += TimelinePropertyRowHeight
                return@forEach
            }

            // A property of several channels has no row of its own: each channel is a track named after both.
            property.curves.filter {
                (it.isListed || property.isPinned || effectiveGroupPinned) && (!curveEditorOnly || it.spec.supportsCurveEditor) && (property.isPinned || selfMatched || matchesText(
                    property.nameState
                ) || matchesText("${property.nameState} ${it.name}"))
            }.forEach { curve ->
                rows += TimelineRow(
                    id = "timeline-channel-${System.identityHashCode(curve)}",
                    label = "${property.nameState} ${curve.name}",
                    depth = depth + 1,
                    y = y,
                    height = TimelineChannelRowHeight,
                    kind = TimelineRowKind.CHANNEL,
                    property = property,
                    curve = curve,
                    locked = propertyLocked,
                    visible = propertyVisible && curve.isVisible,
                    color = curve.color,
                    selected = group.isSelected,
                    pinned = property.isPinned,
                )
                y += TimelineChannelRowHeight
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
    val keys = allProperties().filter { it.isListed }
        .flatMap { property -> property.curves.flatMap { curve -> curve.keyframes.map { it.time } } }
    val lanes = lanes.filter { it.isShown } + groups.flatMap(::listedLanes)
    val edges = lanes.flatMap { lane -> lane.segments.flatMap { listOf(it.start, it.end) } }
    return (keys + edges).minByOrNull { abs(it - time) }?.takeIf { abs(it - time) <= reach } ?: time
}

private fun listedLanes(group: TrackGroup): List<SegmentLane> =
    group.lanes.filter { it.isShown } + group.children.flatMap(::listedLanes)
