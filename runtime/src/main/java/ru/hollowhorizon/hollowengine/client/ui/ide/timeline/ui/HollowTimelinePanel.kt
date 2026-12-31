package ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui

import androidx.compose.runtime.*
import kotlinx.coroutines.isActive
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineController
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelinePlayheadHold
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineViewMode
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.focusGraphSelection
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollHandle
import ru.hollowhorizon.hollowengine.client.ui.scroll.rememberScrollState
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import ru.hollowhorizon.hollowengine.common.utils.Color
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.round

internal const val TimelineScrollStep = 44f
private const val TimelineValueZoomStep = 0.12f
private const val TimelineValuePanStep = 0.08f
internal const val TimelineMinValueSpan = 0.001f
internal const val TimelineMaxValueSpan = 100_000f

/** Changes whenever the edited timeline does; content drawn next to the editor reads it to stay in step. */
val LocalTimelineRevision = staticCompositionLocalOf { 0 }

@Composable
fun HollowTimelineEditor(
    controller: TimelineController,
    refresh: () -> Unit,
    onKeyInput: (Int, Int) -> Boolean = { _, _ -> false },
    keyboardActive: Boolean = true,
    onCapture: () -> Unit = {},
    onSave: () -> Unit = {},
    onLoad: () -> Unit = {},
    features: TimelineFeatures = TimelineFeatures(),
    toolbarCenter: HollowUiContent? = null,
    showTracks: Boolean = true,
    emptyContent: HollowUiContent? = null,
) {
    controller.laneEffects?.invoke()
    val bump = refresh
    val scroll = rememberScrollState()
    DisposableEffect(controller) {
        onDispose {
            controller.finishPlacement(false)
            controller.viewStart = 0f
        }
    }
    val zoomGlide = remember(controller) { TimelineZoomGlide() }
    val curveTransforms = remember(controller) { CurveTransformHost() }
    val segmentTransforms = remember(controller) { SegmentTransformHost() }
    var copyOrigin by remember(controller) { mutableStateOf(UiPointer.Unknown) }
    val playheadHold = remember(controller) { TimelinePlayheadHold() }
    val headerScroll = rememberScrollState()
    val isCurveView = controller.viewMode == TimelineViewMode.CURVES
    val trackScroll = if (isCurveView) headerScroll else scroll
    val rows = timelineRows(controller, curveEditorOnly = isCurveView, readOnly = features.readOnly)
    val rowsHeight = rows.sumOf { it.height.toDouble() }.toFloat()
    val pxPerSec = controller.pixelsPerSecond
    var laneViewport by remember { mutableStateOf(UiRect.Zero) }
    val contentWidth = controller.timelineContentWidth(viewportWidth = laneViewport.width)

    var isScrubbing by remember { mutableStateOf(false) }
    val scrollContentHeight = rowsHeight + if (laneViewport.height > 0f && rowsHeight > laneViewport.height) {
        TimelineScrollbarClearance
    } else {
        0f
    }
    val visibleTimes = controller.visibleTimeRange(scroll.offsetX, laneViewport.width, pxPerSec)

    // Keep the moving focus (playhead while playing, or a dragged keyframe) in view by panning.
    val focusContentX = when {
        controller.placement != null -> controller.timeX(controller.placement!!.time, pxPerSec)
        controller.dragFocusKeyframe != null ->
            controller.timeX(controller.dragFocusKeyframe!!.time, pxPerSec)

        controller.isPlaying || isScrubbing -> controller.timeX(controller.currentTime, pxPerSec)
        else -> null
    }
    if (focusContentX != null) autoPanToContentX(scroll, laneViewport, focusContentX)

    LaunchedEffect(controller) {
        while (isActive) {
            withFrameNanos { now ->
                zoomGlide.advance(now, controller, scroll)
                playheadHold.advance(controller, now)
                syncViewStart(controller, scroll, curveTransforms, segmentTransforms)
            }
        }
    }

    val needsFocus = isCurveView && !controller.graphOverview &&
        rows.any { it.visible && it.curve?.keyframes?.isNotEmpty() == true } &&
        rows.none { it.visible && it.curve != null && controller.isFocused(it.curve) }
    LaunchedEffect(controller, isCurveView, controller.sceneSelectionRevision, needsFocus, controller.trackSearchQuery) {
        if (needsFocus) controller.focusGraphSelection()
        val target = when {
            controller.trackSearchQuery.isNotBlank() -> rows.firstOrNull { !it.pinned }
            isCurveView && controller.focusedCurves.isNotEmpty() -> rows.firstOrNull { it.curve != null && controller.isFocused(it.curve) }
            else -> rows.firstOrNull { it.selected } ?: rows.firstOrNull { it.related }
        }
        if (target != null) {
            val top = target.y - TimelineRulerHeight
            val height = laneViewport.height - TimelineScrollbarClearance
            if (top < trackScroll.offsetY || top + target.height > trackScroll.offsetY + height) {
                trackScroll.scrollTo(y = (top - TimelineGroupRowHeight).coerceAtLeast(0f))
            }
        }
    }

    LaunchedEffect(isCurveView) {
        if (isCurveView) segmentTransforms.finish(confirm = false)
        else curveTransforms.cancel()
    }

    LaunchedEffect(controller.frameTimeRequests) {
        if (controller.frameTimeRequests == 0 || laneViewport.width <= 0f) return@LaunchedEffect
        zoomGlide.stop()
        val usable = laneViewport.width - TimelineLeftPadding - TimelineFrameMargin
        controller.pixelsPerSecond = (usable / controller.workAreaEnd.coerceAtLeast(0.1f))
            .coerceIn(TimelineMinZoom, TimelineMaxZoom)
        // Zero at the left of the view, however far back the lanes go.
        scroll.scrollTo(x = controller.timeX(0f) - TimelineLeftPadding)
        bump()
    }

    LaunchedEffect(controller.centerPlayheadRequests) {
        if (controller.centerPlayheadRequests == 0 || laneViewport.width <= 0f) return@LaunchedEffect
        val playheadX = controller.timeX(controller.currentTime, controller.pixelsPerSecond)
        val target = (playheadX - laneViewport.width / 2f).coerceAtLeast(0f)
        scroll.animateScrollBy(deltaX = target - scroll.offsetX)
        bump()
    }

    val recording = controller.pendingRecording
    if (recording != null && laneViewport.height > 0f) {
        val row = rows.firstOrNull { row ->
            val property = row.property
            property != null && property.id == recording.propertyId &&
                property.curves.indexOf(row.curve) in recording.channels
        }
        SideEffect {
            if (controller.consumeRecording(recording) && row != null) {
                val top = row.y - TimelineRulerHeight
                val height = laneViewport.height - TimelineScrollbarClearance
                if (top < trackScroll.offsetY || top + row.height > trackScroll.offsetY + height) {
                    trackScroll.scrollTo(y = (top - (height - row.height) / 2f).coerceAtLeast(0f))
                }
                if (!controller.isPlaying) autoPanToContentX(scroll, laneViewport, controller.timeX(recording.time))
            }
        }
    }

    Column(
        id = "cutscene-timeline-root",
        tags = listOf("timeline-root"),
        modifier = Modifier.size(100.percent, 100.percent)
            .style(TimelineStylesheet)
            .focusScope()
            .onKeyInput { input ->
                if (controller.placement != null) {
                    if (!input.repeat) when (input.key) {
                        GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> controller.finishPlacement(true)
                        GLFW.GLFW_KEY_ESCAPE -> controller.finishPlacement(false)
                    }
                    input.consume()
                    bump()
                    return@onKeyInput
                }
                if (!features.readOnly && keyboardActive && !input.repeat &&
                    (curveTransforms.key(controller, input.key, input.modifiers) ||
                        (!isCurveView && segmentTransforms.key(controller, input.key, input.modifiers, pxPerSec)))
                ) {
                    input.consume()
                    bump()
                    return@onKeyInput
                }
                if (keyboardActive && !input.repeat && onKeyInput(input.key, input.modifiers)) {
                    if (controller.placement?.followsPointer == true) {
                        copyOrigin = if (isCurveView) UiPointer(curveTransforms.pointerX, curveTransforms.pointerY)
                        else UiPointer(segmentTransforms.pointerX, segmentTransforms.pointerY)
                    }
                    input.consume()
                    playheadHold.press(controller, input.key, input.modifiers)
                }
            },
    ) {
        TimelineToolbar(
            controller,
            onCapture,
            onSave,
            onLoad,
            bump,
            features,
            toolbarCenter = toolbarCenter,
            showControls = showTracks,
        )

        if (!showTracks) {
            emptyContent?.invoke()
            return@Column
        }

        Row(modifier = Modifier.size(100.percent, 0.px).grow(1f)) {
            TimelineHeaders(
                controller = controller,
                rows = rows,
                scroll = headerScroll,
                viewportHeight = laneViewport.height,
                contentHeight = scrollContentHeight,
                trackScroll = trackScroll,
                refresh = bump,
                readOnly = features.readOnly,
            )
            HeaderSplitter(controller, bump)

            Column(modifier = Modifier.size(0.px, 100.percent).grow(1f)) {
                // Ruler: horizontally synced to the lane scroll, pinned vertically.
                Box(
                    id = "timeline-ruler-viewport",
                    tags = listOf("timeline-ruler"),
                    modifier = Modifier.size(100.percent, TimelineRulerHeight.px).clip(),
                ) {
                    Box(
                        modifier = Modifier.position((-scroll.offsetX).px, 0.px)
                            .size(contentWidth.px, TimelineRulerHeight.px),
                    ) {
                        TimeRuler(controller, pxPerSec, contentWidth, visibleTimes, bump) { isScrubbing = it }
                    }
                }

                // Lanes: the only real scroll container; the ruler mirrors its offset.
                Box(
                    id = "timeline-lane-viewport",
                    tags = listOf("timeline-scroll"),
                    modifier = Modifier.size(100.percent, 0.px)
                        .grow(1f)
                        .background(TimelineColors.Background)
                        .clip()
                        .scrollable(state = scroll, vertical = !isCurveView)
                        .onPlaced { laneViewport = it }
                        .onScroll { event -> handleTimelineScroll(event, controller, scroll, zoomGlide, laneViewport, bump) },
                ) {
                    if (isCurveView) {
                        TimelineCurveGraph(
                            controller = controller,
                            lanes = curveLanes(rows, controller),
                            pxPerSec = pxPerSec,
                            contentWidth = contentWidth,
                            height = laneViewport.height,
                            scrollX = scroll.offsetX,
                            visibleTimes = visibleTimes,
                            scroll = scroll,
                            transforms = curveTransforms,
                            refresh = bump,
                        )
                    } else {
                        TimelineLanes(
                            controller = controller,
                            rows = rows,
                            pxPerSec = pxPerSec,
                            contentWidth = contentWidth,
                            contentHeight = scrollContentHeight,
                            viewportHeight = laneViewport.height,
                            rowsHeight = rowsHeight,
                            visibleTimes = visibleTimes,
                            scroll = scroll,
                            segmentTransforms = segmentTransforms,
                            refresh = bump,
                        )
                    }
                    controller.placement?.let { copy ->
                        KeyPlacementOverlay(controller, copy, rows, contentWidth,
                            if (isCurveView) laneViewport.height else maxOf(scrollContentHeight, laneViewport.height),
                            scroll.offsetX, scroll.offsetY, laneViewport, copyOrigin, bump)
                    }
                }
            }
        }
    }
}

private fun syncViewStart(
    controller: TimelineController,
    scroll: UiScrollHandle,
    transforms: CurveTransformHost,
    segmentTransforms: SegmentTransformHost,
) {
    if (transforms.active != null || segmentTransforms.isActive) return
    val targetStart = minOf(0f, timelineMinKeyTime(controller))
    if (targetStart == controller.viewStart) return
    val shift = (controller.viewStart - targetStart) * controller.pixelsPerSecond
    controller.viewStart = targetStart
    scroll.shiftContent(deltaX = shift)
}

/** Drag to give the track list more or less room. */
@Composable
private fun HeaderSplitter(controller: TimelineController, refresh: () -> Unit) {
    val start = remember { floatArrayOf(controller.headerWidth) }
    Box(
        id = "timeline-header-splitter",
        tags = listOf("timeline-splitter"),
        modifier = Modifier.size(2.px, 100.percent)
            .cursor(UiCursorShape.RESIZE_HORIZONTAL)
            .input(hoverable = true, draggable = true)
            .onPress { start[0] = controller.headerWidth }
            .onDrag { event ->
                controller.headerWidth = (start[0] + event.dragTotalX)
                    .coerceIn(TimelineMinHeaderWidth, TimelineMaxHeaderWidth)
                event.consume()
                refresh()
            },
    )
}

/**
 * Wheel handling for the lane viewport, by the keymap: as in Blender, the wheel zooms the time about the middle,
 * Ctrl+wheel goes along the time, Shift+wheel goes down the tracks (in the graph, along the values) and Alt+wheel
 * zooms the values of the graph. A wheel turned sideways always goes along the time.
 */
private fun handleTimelineScroll(
    event: UiEvent,
    controller: TimelineController,
    scroll: UiScrollHandle,
    zoom: TimelineZoomGlide,
    viewport: UiRect,
    refresh: () -> Unit,
) {
    event.consume()
    val modifiers = currentUiKeyModifiers()
    val down = -event.rawScrollY
    val sideways = -event.rawScrollX
    if (sideways != 0f) scroll.animateScrollBy(deltaX = sideways * TimelineScrollStep)
    if (down != 0f) {
        val curves = controller.viewMode == TimelineViewMode.CURVES && viewport.height > 0f
        when {
            HollowKeys.WHEEL_ZOOM_TIME.matchesWheel(modifiers) -> zoom.zoomBy(controller, scroll, viewport.width, down)
            HollowKeys.WHEEL_ALONG_TIME.matchesWheel(modifiers) -> scroll.animateScrollBy(deltaX = down * TimelineScrollStep)
            HollowKeys.WHEEL_ZOOM_VALUES.matchesWheel(modifiers) -> if (curves) zoomValuesAt(controller, event.y - viewport.y, viewport.height, down)
            HollowKeys.WHEEL_SCROLL.matchesWheel(modifiers) -> if (curves) {
                val axis = controller.curveAxis
                axis.glideTo(axis.targetCenter - down * axis.targetSpan * TimelineValuePanStep, axis.targetSpan)
            } else {
                scroll.animateScrollBy(deltaY = down * TimelineScrollStep)
            }
        }
    }
    refresh()
}

/** Zooms the values of the graph [notches] around the value [localY] pixels down a graph [height] tall. */
private fun zoomValuesAt(controller: TimelineController, localY: Float, height: Float, notches: Float) {
    val axis = controller.curveAxis
    val cursorValue = curveYToValue(localY, controller.curveValueCenter, controller.curveValueSpan, height)
    val span = (axis.targetSpan * (1f + notches * TimelineValueZoomStep)).coerceIn(TimelineMinValueSpan, TimelineMaxValueSpan)
    axis.glideTo(cursorValue + (localY - height * 0.5f) / height * span, span)
}

internal fun scrollTrackList(event: UiEvent, tracks: UiScrollHandle) {
    event.consume()
    if (event.rawScrollY != 0f) tracks.animateScrollBy(deltaY = -event.rawScrollY * TimelineScrollStep)
}

@Composable
private fun TimeRuler(
    controller: TimelineController,
    pxPerSec: Float,
    contentWidth: Float,
    visibleTimes: ClosedFloatingPointRange<Float>,
    refresh: () -> Unit,
    onScrubbingChange: (Boolean) -> Unit,
) {
    Box(
        id = "timeline-ruler",
        modifier = Modifier.size(contentWidth.px, TimelineRulerHeight.px)
            .cursor(UiCursorShape.HAND)
            .onPress { event ->
                if (event.button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return@onPress
                onScrubbingChange(true)
                controller.clearSelectedItems()
                controller.applyCurrentTime(
                    controller.snapPlayhead(controller.timelineTimeAt(event.localX, pxPerSec), pxPerSec)
                )
                refresh()
            }
            .onDrag { event ->
                controller.applyCurrentTime(
                    controller.snapPlayhead(controller.timelineTimeAt(event.localX, pxPerSec), pxPerSec)
                )
                event.consume()
                refresh()
            }
            .onRelease { onScrubbingChange(false) },
    ) {
        val majorStep = rulerMajorStep(pxPerSec)
        val minorPerMajor = 5
        val start = visibleTimes.start.coerceAtLeast(controller.timeAtX(0f, pxPerSec))
        val end = visibleTimes.endInclusive.coerceIn(start, controller.timeAtX(contentWidth, pxPerSec))
        val first = floor(start / majorStep).toInt()
        val last = ceil(end / majorStep).toInt()
        for (mark in first..last) {
            val second = mark * majorStep
            val x = controller.timeX(second, pxPerSec)
            Box(
                modifier = Modifier.position(x.px, (TimelineRulerHeight - 6f).px)
                    .size(1.px, 6.px)
                    .background(TimelineColors.Muted),
            )
            Text(
                formatSeconds(second),
                tags = listOf("timeline-ruler-label"),
                modifier = Modifier.position((x + 3f).px, 2.px),
            )
            if (pxPerSec > 60f) {
                val minorStep = majorStep / minorPerMajor
                for (i in 1 until minorPerMajor) {
                    val mx = controller.timeX(second + i * minorStep, pxPerSec)
                    Box(
                        modifier = Modifier.position(mx.px, (TimelineRulerHeight - 3f).px)
                            .size(1.px, 3.px)
                            .background(TimelineColors.Grid),
                    )
                }
            }
        }
        WorkAreaHandle(controller, pxPerSec, refresh)
        // Playhead head riding on the ruler: a thin line topped by a glowing marker.
        val px = controller.timeX(controller.currentTime, pxPerSec)
        Box(
            modifier = Modifier.position((px - 0.5f).px, 0.px)
                .size(1.px, TimelineRulerHeight.px)
                .background(controller.playheadColor),
        )
        Box(
            modifier = Modifier.position((px - 5f).px, 0.px)
                .size(10.px, 10.px)
                .shape(PlayheadHeadShape, UiPaint.Color(controller.playheadColor)),
        )
    }
}

/** Room left after the end of the work area when it is fitted into the lanes. */
private const val TimelineFrameMargin = 24f

private fun rulerMajorStep(pxPerSec: Float): Float = when {
    pxPerSec < 20f -> 5f
    pxPerSec < 60f -> 1f
    pxPerSec < 160f -> 0.5f
    else -> 0.25f
}

@Composable
private fun WorkAreaHandle(controller: TimelineController, pxPerSec: Float, refresh: () -> Unit) {
    val x = controller.timeX(controller.workAreaEnd, pxPerSec)
    val color = if (controller.isWorkAreaSelected) Color.WHITE else TimelineColors.Accent
    // work-area end captured at grab, so total-offset dragging stays in sync past the min bound.
    var dragStartEnd by remember { mutableStateOf(0f) }
    // A ']' bracket capping the usable area: spine on the work-area line, ticks pointing back into it.
    Box(
        id = "timeline-work-area-end",
        modifier = Modifier.position((x - 6f).px, 0.px)
            .size(8.px, TimelineRulerHeight.px)
            .cursor(UiCursorShape.RESIZE_HORIZONTAL)
            .onPress {
                controller.clearSelection()
                controller.isWorkAreaSelected = true
                dragStartEnd = controller.workAreaEnd
                refresh()
            }
            .onDrag { event ->
                val raw = (dragStartEnd + timelineTimeDelta(event.dragTotalX, pxPerSec)).coerceAtLeast(0.1f)
                val next = snapTimelineTime(raw).coerceAtLeast(0.1f)
                controller.resizeWorkArea(if (event.modifiers == 0) round(next * 100f) / 100f else next)
                controller.isWorkAreaSelected = true
                event.consume()
                refresh()
            },
    ) {
        Box(modifier = Modifier.position(6.px, 0.px).size(2.px, TimelineRulerHeight.px).background(color))
        Box(modifier = Modifier.position(0.px, 0.px).size(6.px, 2.px).background(color))
        Box(modifier = Modifier.position(0.px, (TimelineRulerHeight - 2f).px).size(6.px, 2.px).background(color))
    }
}

@Composable
internal fun Playhead(controller: TimelineController, pxPerSec: Float, rowsHeight: Float) {
    val x = controller.timeX(controller.currentTime, pxPerSec)
    Box(
        id = "timeline-playhead",
        modifier = Modifier.position((x - 0.5f).px, 0.px)
            .size(1.px, rowsHeight.coerceAtLeast(1f).px)
            .background(controller.playheadColor)
            .inputTransparent(),
    )
}
