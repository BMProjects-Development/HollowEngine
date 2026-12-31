package ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui

import androidx.compose.runtime.*
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.SegmentLane
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineController
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineSegment
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineSnap
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.shape.GenericShape
import ru.hollowhorizon.hollowengine.client.ui.shape.Shape
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import ru.hollowhorizon.hollowengine.client.ui.widgets.tooltipOnHover
import ru.hollowhorizon.hollowengine.common.animation.AnimationClipPlacement
import ru.hollowhorizon.hollowengine.common.utils.Color
import java.util.*
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** How wide the grips at the ends of a segment are, where a drag trims it instead of moving it. */
private const val EdgeGrip = 6f

/** The size of the dot on the top edge that drags where a fade ends. */
private const val FadeDot = 7f

/** Diagonal stripe geometry inside a clip block (running top-left to bottom-right). */
private const val StripeWidth = 6f
private const val StripeStep = 14f
private const val MaxStripes = 240
private const val BottomDotSize = 2.6f
private const val BottomDotMarginY = 5f

/** The shortest a segment can be dragged to. */
private const val MinLength = 0.05f

/** How far, in pixels, a segment is dragged up or down before it leaves its row. */
private const val RowDragThreshold = 4f

/** How quickly a dropped segment settles into its row, per second. */
private const val SettleRate = 18f

/** What a press on a segment does as it is dragged. */
private enum class SegmentGrip { MOVE, START, END, FADE_IN, FADE_OUT }

/** Where a segment was when the press began, which every drag event measures from. */
private class SegmentDrag {
    var grip = SegmentGrip.MOVE
    var start = 0f
    var length = 0f
    var fadeIn = 0f
    var fadeOut = 0f
    var trimIn = 0f
    var speed = 1f
    var row = 0
    var active = false
    var moved = false
    var openOnRelease = false
    var nextMarker: TimelineSegment? = null
    var multiStarts: List<Pair<TimelineController.SegmentPick, Float>> = emptyList()

    /** Whether the drag has left the row it started on, and the segment follows the pointer up and down. */
    var acrossRows by mutableStateOf(false)

    fun begin(
        segment: TimelineSegment,
        grip: SegmentGrip,
        openOnRelease: Boolean = false,
        multiStarts: List<Pair<TimelineController.SegmentPick, Float>> = emptyList(),
    ) {
        this.grip = grip
        active = true
        start = segment.start
        length = segment.length
        fadeIn = segment.fadeIn
        fadeOut = segment.fadeOut
        trimIn = segment.trimIn
        speed = segment.speed
        row = segment.row
        moved = false
        this.openOnRelease = openOnRelease
        nextMarker = null
        this.multiStarts = multiStarts
        acrossRows = false
    }
}

/** The segments of [lane], on the rows the lane gives them, inside the lane's own row. */
@Composable
internal fun SegmentLaneContent(
    row: TimelineRow,
    lane: SegmentLane,
    controller: TimelineController,
    pxPerSec: Float,
    visibleTimes: ClosedFloatingPointRange<Float>,
    hotSegments: Set<TimelineSegment>,
    refresh: () -> Unit,
    onMenu: (UiEvent, TimelineSegment) -> Unit,
) {
    if (lane.markers) {
        val columns = lane.segments.groupBy { it.start }.toSortedMap()
        val times = columns.keys.toList()
        times.forEachIndexed { index, time ->
            val left = keyHitWidth(times.getOrNull(index - 1)?.let { time - it }, pxPerSec)
            val right = keyHitWidth(times.getOrNull(index + 1)?.let { it - time }, pxPerSec)
            val markers = columns.getValue(time)
            for ((i, segment) in markers.withIndex()) key(segment.id) {
                val next = if (markers.size > 1) markers[(i + 1) % markers.size] else null
                Block(row, lane, segment, controller, pxPerSec, visibleTimes, segment in hotSegments, refresh, onMenu, left, right, next)
            }
        }
        return
    }
    lane.segments.forEach { segment ->
        key(segment.id) {
            Block(row, lane, segment, controller, pxPerSec, visibleTimes, segment in hotSegments, refresh, onMenu)
        }
    }
}

@Composable
private fun Block(
    row: TimelineRow,
    lane: SegmentLane,
    segment: TimelineSegment,
    controller: TimelineController,
    pxPerSec: Float,
    visibleTimes: ClosedFloatingPointRange<Float>,
    preview: Boolean,
    refresh: () -> Unit,
    onMenu: (UiEvent, TimelineSegment) -> Unit,
    left: Float = TimelineKeyframeSize / 2f,
    right: Float = TimelineKeyframeSize / 2f,
    next: TimelineSegment? = null,
) {
    val levels = row.levels
    val level = levels[segment] ?: 0
    val drag = remember { SegmentDrag() }
    val selected = controller.isSegmentSelected(segment)
    val x = controller.timeX(segment.start, pxPerSec)
    val width = (segment.length * pxPerSec).coerceAtLeast(2f)
    val height = lane.levelHeight - 4f
    val color = segment.color.timelineTint(if (row.visible) 1f else 0.4f)
    val slot = level * lane.levelHeight + 2f

    var shownY by remember { mutableStateOf(slot) }
    var dragY by remember { mutableStateOf(0f) }
    if (!lane.markers) LaunchedEffect(slot, drag.acrossRows) {
        if (drag.acrossRows) return@LaunchedEffect
        var last = 0L
        while (abs(shownY - slot) > 0.25f) {
            withFrameNanos { now ->
                val step = if (last == 0L) 1f / 60f else (now - last) / 1e9f
                last = now
                shownY += (slot - shownY) * min(1f, step * SettleRate)
            }
        }
        shownY = slot
    }
    val y = if (drag.acrossRows) drag.row * lane.levelHeight + 2f + dragY else shownY

    fun press(event: UiEvent, grip: SegmentGrip): Boolean {
        val openShortcut =
            grip == SegmentGrip.MOVE && HollowKeys.TIMELINE_OPEN_SOURCE.matchesMouse(event.button, event.modifiers)
        if (openShortcut && segment.onOpenSource != null) {
            drag.begin(segment, grip, openOnRelease = true)
            event.consume()
            return true
        }
        if (row.locked) return false
        val additive = grip == SegmentGrip.MOVE && event.isAdditiveSelection()
        if (event.isRightButton()) {
            if (!controller.isSegmentSelected(segment)) controller.selectSegment(lane, segment)
            onMenu(event, segment)
            event.consume()
            refresh()
            return false
        }
        if (!event.isLeftButton()) return false
        if (additive) {
            controller.toggleSegmentSelection(lane, segment)
            event.consume()
            refresh()
            return false
        }
        if (!controller.isSegmentSelected(segment) || grip != SegmentGrip.MOVE) {
            controller.selectSegment(lane, segment)
        }
        val multi = if (grip == SegmentGrip.MOVE && controller.selectedSegments.size > 1) {
            controller.selectedSegments.map { it to it.segment.start }
        } else emptyList()
        drag.begin(segment, grip, openOnRelease = false, multiStarts = multi)
        if (selected && multi.isEmpty()) drag.nextMarker = next
        event.consume()
        refresh()
        return true
    }

    fun move(event: UiEvent) {
        if (!drag.active || row.locked || drag.openOnRelease || !event.isLeftButton()) return
        if (abs(event.dragTotalX) <= MinDragUnit && abs(event.dragTotalY) <= MinDragUnit && !drag.moved) return
        val isMultiMove = drag.grip == SegmentGrip.MOVE && drag.multiStarts.size > 1
        var wanted: Int? = null
        if (!isMultiMove && lane.arranged && drag.grip == SegmentGrip.MOVE && (drag.acrossRows || abs(event.dragTotalY) > RowDragThreshold)) {
            drag.acrossRows = true
            lane.isRearranging = true
            dragY = event.dragTotalY
            val lowest = lane.segments.filter { it !== segment }.maxOfOrNull { it.row } ?: -1
            wanted = (drag.row + (event.dragTotalY / lane.levelHeight).roundToInt()).coerceIn(0, lowest + 1)
        }
        val timeStretchHeld = HollowKeys.TIMELINE_TIME_STRETCH.isHeld()
        drag(
            drag,
            segment,
            timelineTimeDelta(event.dragTotalX, pxPerSec),
            lane,
            controller,
            pxPerSec,
            wanted,
            timeStretchHeld = timeStretchHeld,
        )
        event.consume()
        refresh()
    }

    fun release() {
        if (!drag.active) return
        drag.active = false
        val shouldOpen = !drag.moved && drag.openOnRelease
        drag.openOnRelease = false
        if (drag.acrossRows) {
            shownY = drag.row * lane.levelHeight + 2f + dragY
            drag.acrossRows = false
            lane.isRearranging = false
        }
        if (shouldOpen) {
            segment.onOpenSource?.invoke()
            return
        }
        if (row.locked) return
        if (!drag.moved) {
            drag.nextMarker?.let {
                controller.selectSegment(lane, it)
                refresh()
            }
            return
        }
        drag.moved = false
        val multi = drag.multiStarts
        drag.multiStarts = emptyList()
        if (multi.size > 1) {
            controller.commitSegmentBatch(multi.map { it.first })
        } else {
            lane.onEdit?.invoke(segment)
        }
        refresh()
    }

    if (lane.markers || segment.point) {
        Box(
            id = "marker-${lane.id}-${segment.id}",
            tags = buildList {
                add("timeline-keyframe")
                add("timeline-marker")
                if (selected) add("selected")
                if (preview) add("marquee-hit")
            },
            modifier = Modifier.position((x - left).px, (y + (height - TimelineKeyframeSize) / 2f).px)
                .size((left + right).px, TimelineKeyframeSize.px).layer(if (selected) 1 else 0)
                .input(hoverable = true, clickable = true, draggable = true).cursor(UiCursorShape.MOVE)
                .tooltipOnHover("${segment.label}: ${keyTimeLabel(segment.start)}")
                .onPress { press(it, SegmentGrip.MOVE) }.onDrag(::move).onRelease { release() },
        ) {
            Box(tags = listOf("timeline-keyframe-visual"), modifier = Modifier
                .position((left - TimelineKeyframeSize / 2f).px, 0.px).size(TimelineKeyframeSize.px, TimelineKeyframeSize.px)
                .shape(TimelineDiamondShape).shapeFill(keyframeColor(color, selected, row.visible)).inputTransparent())
        }
        return
    }

    val alphaScale = if (row.visible) 1f else 0.45f
    val bodyFill = color.interpolate(DarkClipBase, if (selected) 0.40f else 0.56f).mulAlpha(0.94f * alphaScale)
    val borderColor = (if (preview) Color.WHITE else if (selected) color.interpolate(Color.WHITE, 0.55f) else color).mulAlpha(0.95f * alphaScale)
    val stripeColor = color.mulAlpha((if (selected) 0.19f else 0.14f) * alphaScale)
    val showSubtitle = !lane.compact && width >= 40f

    Box(
        id = "segment-${lane.id}-${segment.id}",
        tags = buildList {
            add("timeline-segment")
            if (preview) add("marquee-hit")
            if (selected) add("selected")
        },
        modifier = Modifier.position(x.px, y.px).size(width.px, height.px).background(bodyFill)
            .border(1.px, borderColor, radius = 4f).clip()
            .then(if (lane.compact) Modifier.tooltipOnHover("${segment.label} | ${formatSegmentRange(segment)}") else Modifier)
            .drawBehind(key = listOf(width.roundToInt(), height.roundToInt(), selected, color, row.visible)) {
                if (!lane.compact && lane.waveform == null) drawDiagonalHatching(width, height, stripeColor)
                if (width > 4f) {
                    drawRect(
                        UiRect(1f, 1f, (width - 2f).coerceAtLeast(0f), 1f),
                        UiPaint.Color(borderColor.mulAlpha(if (selected) 0.35f else 0.16f)),
                    )
                }
            }.input(hoverable = true, clickable = true, draggable = true).cursor(UiCursorShape.MOVE)
            .onPress { event -> press(event, SegmentGrip.MOVE) }.onDrag(::move).onRelease { release() },
    ) {
        val rise = minOf(width, segment.fadeIn * pxPerSec)
        val fall = minOf(width, segment.fadeOut * pxPerSec)
        if (rise > 0f) Fade(0f, rise, height, rising = true)
        if (fall > 0f) Fade(width - fall, fall, height, rising = false)
        CycleDots(segment, width, height, pxPerSec, alphaScale)
        lane.waveform?.invoke(segment)?.let { wave -> SegmentWave(wave, segment, width, height, pxPerSec, visibleTimes, color) }
        if (lane.crossfades) {
            CrossfadeOverlays(lane, segment, level, levels, width, height, pxPerSec)
        }
        val textWidth = (width - 12f).coerceAtLeast(0f)
        if (textWidth >= 8f) {
            Text(
                formatSegmentTitle(segment),
                tags = listOf("timeline-segment-label"),
                modifier = Modifier.position(6.px, 2.px).size(textWidth.px, 11.px).inputTransparent(),
            )
            if (showSubtitle && lane.waveform == null) {
                Text(
                    formatSegmentRange(segment),
                    tags = listOf("timeline-segment-sublabel"),
                    modifier = Modifier.position(6.px, 12.px).size(textWidth.px, 9.px).inputTransparent(),
                )
            }
        }
        val gripTop = if (segment.fades) FadeDot + 1f else 0f
        val gripHeight = (height - gripTop).coerceAtLeast(4f)
        Grip("start", 0f, gripTop, EdgeGrip, gripHeight, ::press, ::move, ::release, SegmentGrip.START, lane, segment)
        Grip("end", width - EdgeGrip, gripTop, EdgeGrip, gripHeight, ::press, ::move, ::release, SegmentGrip.END, lane, segment)
        if (segment.fades) {
            FadeHandle(
                "fade-in",
                (segment.fadeIn * pxPerSec).coerceIn(FadeDot * 0.5f, (width - FadeDot * 0.5f).coerceAtLeast(FadeDot * 0.5f)),
                active = segment.fadeIn > 0f, ::press, ::move, ::release, SegmentGrip.FADE_IN, lane, segment
            )
            FadeHandle(
                "fade-out",
                (width - segment.fadeOut * pxPerSec).coerceIn(FadeDot * 0.5f, (width - FadeDot * 0.5f).coerceAtLeast(FadeDot * 0.5f)),
                active = segment.fadeOut > 0f, ::press, ::move, ::release, SegmentGrip.FADE_OUT, lane, segment
            )
        }
    }
}

/** A strip at an end of a block that trims it. */
@Composable
private fun Grip(
    name: String,
    x: Float,
    y: Float,
    width: Float,
    height: Float,
    press: (UiEvent, SegmentGrip) -> Boolean,
    move: (UiEvent) -> Unit,
    release: () -> Unit,
    grip: SegmentGrip,
    lane: SegmentLane,
    segment: TimelineSegment,
) {
    Box(
        id = "segment-${lane.id}-${segment.id}-$name",
        tags = listOf("timeline-segment-grip"),
        modifier = Modifier.position(x.px, y.px).size(width.px, height.px)
            .input(hoverable = true, clickable = true, draggable = true).cursor(UiCursorShape.RESIZE_HORIZONTAL)
            .onPress { event -> press(event, grip) }.onDrag(move).onRelease { release() },
    )
}

/** The dot on the top edge of a block where a fade ends, dragged along to make the fade longer or shorter. */
@Composable
private fun FadeHandle(
    name: String,
    x: Float,
    active: Boolean,
    press: (UiEvent, SegmentGrip) -> Boolean,
    move: (UiEvent) -> Unit,
    release: () -> Unit,
    grip: SegmentGrip,
    lane: SegmentLane,
    segment: TimelineSegment,
) {
    Box(
        id = "segment-${lane.id}-${segment.id}-$name",
        tags = buildList {
            add("timeline-fade-handle")
            if (active) add("active")
        },
        modifier = Modifier.position((x - FadeDot / 2f).px, 1.px).size(FadeDot.px, FadeDot.px)
            .input(hoverable = true, clickable = true, draggable = true).cursor(UiCursorShape.RESIZE_HORIZONTAL)
            .onPress { event -> press(event, grip) }.onDrag(move).onRelease { release() },
    )
}

@Composable
private fun Fade(x: Float, width: Float, height: Float, rising: Boolean) {
    Box(
        modifier = Modifier.position(x.px, 0.px).size(width.coerceAtLeast(1f).px, height.px).inputTransparent()
            .drawBehind {
                drawShape(if (rising) FadeInShape else FadeOutShape, UiPaint.Color(FadeShade))
            },
    )
}

private const val MinNotchSpacingPx = 10f

private fun formatSegmentTitle(segment: TimelineSegment): String {
    val speedBadge = if (abs(segment.speed - 1f) >= 0.01f) {
        val raw = String.format(Locale.ROOT, "%.2f", segment.speed).trimEnd('0').trimEnd('.')
        "${raw}×"
    } else null
    val suffix = listOfNotNull(segment.badge, speedBadge).joinToString(" ")
    return if (suffix.isEmpty()) segment.label else "${segment.label}  $suffix"
}

private fun formatSegmentRange(segment: TimelineSegment): String {
    if (TimelineSnap.enabled && TimelineSnap.fps > 0) {
        val fps = TimelineSnap.fps
        val startFrame = (segment.start * fps).roundToInt()
        val endFrame = (segment.end * fps).roundToInt()
        return "$startFrame-$endFrame"
    }
    val startStr = String.format(Locale.ROOT, "%.1f", segment.start)
    val endStr = String.format(Locale.ROOT, "%.1f", segment.end)
    return "$startStr-${endStr}s"
}

private fun UiCanvasDrawScope.drawDiagonalHatching(width: Float, height: Float, color: Color) {
    val innerW = width - 2f
    val innerH = height - 2f
    if (innerW <= 2f || innerH <= 2f) return

    val minS = -innerH
    val maxS = innerW
    val span = maxS - minS
    val step = if (span / StripeStep > MaxStripes) span / MaxStripes else StripeStep
    val bandWidth = StripeWidth.coerceAtMost(step * 0.55f)

    val shape = GenericShape {
        val ptsX = FloatArray(8)
        val ptsY = FloatArray(8)
        var s = minS
        while (s < maxS) {
            val a = s
            val b = s + bandWidth
            var count = 0
            fun addPt(px: Float, py: Float) {
                if (count > 0 && abs(ptsX[count - 1] - px) < 1e-3f && abs(ptsY[count - 1] - py) < 1e-3f) return
                ptsX[count] = px
                ptsY[count] = py
                count++
            }
            // Top edge: y = 0, x in [max(0, a), min(innerW, b)]
            val top0 = max(0f, a)
            val top1 = min(innerW, b)
            if (top0 <= top1) {
                addPt(1f + top0, 1f)
                addPt(1f + top1, 1f)
            }
            // Right edge: x = innerW, y in [max(0, innerW - b), min(innerH, innerW - a)]
            val right0 = max(0f, innerW - b)
            val right1 = min(innerH, innerW - a)
            if (right0 <= right1) {
                addPt(1f + innerW, 1f + right0)
                addPt(1f + innerW, 1f + right1)
            }
            // Bottom edge: y = innerH, x in [max(0, a + innerH), min(innerW, b + innerH)] (right-to-left)
            val bot0 = max(0f, a + innerH)
            val bot1 = min(innerW, b + innerH)
            if (bot0 <= bot1) {
                addPt(1f + bot1, 1f + innerH)
                addPt(1f + bot0, 1f + innerH)
            }
            // Left edge: x = 0, y in [max(0, -b), min(innerH, -a)] (bottom-to-top)
            val left0 = max(0f, -b)
            val left1 = min(innerH, -a)
            if (left0 <= left1) {
                addPt(1f, 1f + left1)
                addPt(1f, 1f + left0)
            }
            if (count >= 2 && abs(ptsX[0] - ptsX[count - 1]) < 1e-3f && abs(ptsY[0] - ptsY[count - 1]) < 1e-3f) {
                count--
            }
            if (count >= 3) {
                moveTo(ptsX[0], ptsY[0])
                for (i in 1 until count) lineTo(ptsX[i], ptsY[i])
                close()
            }
            s += step
        }
    }
    drawShape(shape, UiPaint.Color(color))
}

@Composable
private fun CycleDots(
    segment: TimelineSegment,
    width: Float,
    height: Float,
    pxPerSec: Float,
    alphaScale: Float,
) {
    if (width < MinNotchSpacingPx) return
    val cycleOffsets = segment.cycleNotchOffsets()
    if (cycleOffsets.isEmpty()) return
    Box(
        modifier = Modifier.position(0.px, 0.px).size(width.px, height.px).inputTransparent().drawBehind(
            key = listOf(
                width.roundToInt(),
                height.roundToInt(),
                cycleOffsets.size,
                pxPerSec.roundToInt(),
                alphaScale
            )
        ) {
            val dotY = (height - BottomDotMarginY).coerceAtLeast(2f)
            val dotRadius = BottomDotSize * 0.5f
            val cyclePaint = UiPaint.Color(CycleDotColor.mulAlpha(0.85f * alphaScale))
            val hairlinePaint = UiPaint.Color(NotchLineColor.mulAlpha(0.16f * alphaScale))

            var lastX = -MinNotchSpacingPx
            for (offset in cycleOffsets) {
                val cx = offset * pxPerSec
                if (cx <= 3f || cx >= width - 3f) continue
                if (cx - lastX < MinNotchSpacingPx) continue
                lastX = cx
                drawRect(UiRect(cx - 0.5f, 1f, 1f, (height - 2f).coerceAtLeast(0f)), hairlinePaint)
                drawRect(
                    UiRect(cx - dotRadius, dotY - dotRadius, BottomDotSize, BottomDotSize),
                    cyclePaint,
                    radius = dotRadius
                )
            }
        },
    )
}

/** Marks same-row overlap regions where two clips automatically S-curve crossfade into each other. */
@Composable
private fun CrossfadeOverlays(
    lane: SegmentLane,
    segment: TimelineSegment,
    level: Int,
    levels: Map<TimelineSegment, Int>,
    width: Float,
    height: Float,
    pxPerSec: Float,
) {
    lane.segments.forEach { other ->
        if (other === segment || (levels[other] ?: 0) != level) return@forEach
        val overlapStart = max(segment.start, other.start)
        val overlapEnd = min(segment.end, other.end)
        if (overlapEnd - overlapStart <= GapEpsilon) return@forEach
        val localX = ((overlapStart - segment.start) * pxPerSec).coerceIn(0f, width)
        val overlapWidth = ((overlapEnd - overlapStart) * pxPerSec).coerceIn(0f, width - localX)
        if (overlapWidth < 2f) return@forEach
        val incoming = segment.start >= other.start
        Box(
            modifier = Modifier.position(localX.px, 0.px).size(overlapWidth.px, height.px).inputTransparent()
                .drawBehind {
                    drawShape(if (incoming) FadeInShape else FadeOutShape, UiPaint.Color(CrossfadeShade))
                    drawRect(UiRect(0f, 0f, 1f, height), UiPaint.Color(CrossfadeBorderColor))
                    if (overlapWidth >= 3f) {
                        drawRect(UiRect(overlapWidth - 1f, 0f, 1f, height), UiPaint.Color(CrossfadeBorderColor))
                    }
                },
        )
    }
}

private fun drag(
    drag: SegmentDrag,
    segment: TimelineSegment,
    delta: Float,
    lane: SegmentLane,
    controller: TimelineController,
    pxPerSec: Float,
    row: Int? = null,
    timeStretchHeld: Boolean = false,
) {
    val excluded = Collections.newSetFromMap(IdentityHashMap<TimelineSegment, Boolean>()).apply {
        add(segment)
        drag.multiStarts.forEach { add(it.first.segment) }
    }
    val baseMagnets = collectSegmentMagnets(controller, excluded)
    val reach = SegmentMagnetPixels / pxPerSec
    fun stick(time: Float, extra: List<Float> = emptyList()): Float? = nearestMagnet(time, baseMagnets, reach, extra)

    val end = drag.start + drag.length
    val stretching = timeStretchHeld && segment.supportsTimeStretch
    when (drag.grip) {
        SegmentGrip.MOVE -> {
            if (drag.multiStarts.size > 1) {
                val minStart = drag.multiStarts.minOf { it.second }
                val baseShift = snapTimelineTime(drag.start + delta) - drag.start
                var bestDist = reach
                var snappedShift: Float? = null
                for ((pick, origStart) in drag.multiStarts) {
                    val s = origStart + baseShift
                    nearestMagnet(s, baseMagnets, bestDist)?.let { target ->
                        bestDist = abs(target - s)
                        snappedShift = target - origStart
                    }
                    if (!pick.lane.markers) {
                        val e = s + pick.segment.length
                        nearestMagnet(e, baseMagnets, bestDist)?.let { target ->
                            bestDist = abs(target - e)
                            snappedShift = target - (origStart + pick.segment.length)
                        }
                    }
                }
                val finalShift = max(-minStart, snappedShift ?: baseShift)
                drag.multiStarts.forEach { (pick, origStart) ->
                    pick.segment.start = (origStart + finalShift).coerceAtLeast(0f)
                }
                drag.moved = true
                return
            }
            var start = snapTimelineTime(drag.start + delta)
            val byStart = stick(start)
            val byEnd = stick(start + segment.length)
            start = when {
                byStart != null && (byEnd == null || abs(byStart - start) <= abs(byEnd - start - segment.length)) -> byStart
                byEnd != null -> byEnd - segment.length
                else -> start
            }.coerceAtLeast(0f)
            val wanted = row ?: segment.row
            when {
                !lane.exclusive -> segment.row = wanted
                lane.fits(segment, wanted, start) -> segment.row = wanted
                lane.fits(segment, segment.row, start) -> Unit
                else -> start = lane.gap(segment).let { (left, right) ->
                    if (right - left < segment.length) segment.start else start.coerceIn(left, right - segment.length)
                }
            }
            segment.start = start
        }

        SegmentGrip.START -> {
            val left = if (lane.exclusive) lane.gap(segment).first else 0f
            val wanted = snapTimelineTime(drag.start + delta).let { stick(it) ?: it }
            val minimum = minOf(MinLength, drag.length)
            val start = wanted.coerceIn(left, (end - minimum).coerceAtLeast(left))
            val nextLength = (end - start).coerceAtLeast(minimum)
            segment.start = start
            segment.length = nextLength
            segment.setFades(drag.fadeIn, drag.fadeOut, editingStart = true)
            if (stretching) {
                val contentSpan = drag.length * drag.speed
                segment.trimIn = drag.trimIn
                segment.speed = (contentSpan / nextLength).coerceIn(
                    AnimationClipPlacement.MIN_SPEED,
                    AnimationClipPlacement.MAX_SPEED,
                )
            } else {
                segment.speed = drag.speed
                segment.trimIn = (drag.trimIn + (start - drag.start) * drag.speed).coerceAtLeast(0f)
            }
        }

        SegmentGrip.END -> {
            val right = if (lane.exclusive) lane.gap(segment).second else Float.MAX_VALUE
            val cycleMagnets = if (stretching || TimelineSnap.isFree) emptyList() else {
                TimelineSegment.cycleSnapEnds(
                    anchorStart = drag.start,
                    anchorTrimIn = drag.trimIn,
                    anchorSpeed = drag.speed,
                    sourceDuration = segment.sourceDuration,
                    maxReachTime = max(end + delta, drag.start) + reach * 4f + (segment.sourceDuration ?: 0f),
                )
            }
            val wanted = snapTimelineTime(end + delta).let { stick(it, cycleMagnets) ?: it }
            val nextLength = (wanted.coerceAtMost(right) - drag.start).coerceAtLeast(minOf(MinLength, drag.length))
            segment.length = nextLength
            segment.setFades(drag.fadeIn, drag.fadeOut, editingStart = false)
            segment.trimIn = drag.trimIn
            if (stretching) {
                val contentSpan = drag.length * drag.speed
                segment.speed = (contentSpan / nextLength).coerceIn(
                    AnimationClipPlacement.MIN_SPEED,
                    AnimationClipPlacement.MAX_SPEED,
                )
            } else {
                segment.speed = drag.speed
            }
        }

        SegmentGrip.FADE_IN -> segment.setFades(drag.fadeIn + delta, drag.fadeOut, editingStart = true)
        SegmentGrip.FADE_OUT -> segment.setFades(drag.fadeIn, drag.fadeOut - delta, editingStart = false)
    }
    drag.moved = true
}

/** The free stretch around [segment] on its row: from the end of the neighbor before it to the start of the one after. */
private fun SegmentLane.gap(segment: TimelineSegment): Pair<Float, Float> {
    val others = neighbors(segment)
    val left = others.filter { it.end <= segment.start + GapEpsilon }.maxOfOrNull { it.end } ?: 0f
    val right = others.filter { it.start >= segment.end - GapEpsilon }.minOfOrNull { it.start } ?: Float.MAX_VALUE
    return left to right
}

private const val GapEpsilon = 1e-4f

private val DarkClipBase = Color(0.06f, 0.06f, 0.08f, 1f)
private val FadeShade = Color(0f, 0f, 0f, 0.35f)
private val CrossfadeShade = Color(1f, 1f, 1f, 0.16f)
private val CrossfadeBorderColor = Color(1f, 1f, 1f, 0.32f)
private val NotchLineColor = Color(1f, 1f, 1f, 0.24f)
private val CycleDotColor = Color.WHITE

/** The shaded half of a fade in: what the block does not yet cover, above the line from its start up to full. */
private val FadeInShape: Shape = GenericShape { size ->
    moveTo(0f, 0f)
    lineTo(size.width, 0f)
    lineTo(0f, size.height)
    close()
}

private val FadeOutShape: Shape = GenericShape { size ->
    moveTo(0f, 0f)
    lineTo(size.width, 0f)
    lineTo(size.width, size.height)
    close()
}
