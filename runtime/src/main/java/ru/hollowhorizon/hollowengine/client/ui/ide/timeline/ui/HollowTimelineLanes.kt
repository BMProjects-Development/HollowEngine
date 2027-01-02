package ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui

import androidx.compose.runtime.*
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDrag
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollHandle
import ru.hollowhorizon.hollowengine.client.ui.shape.GenericShape
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import ru.hollowhorizon.hollowengine.client.ui.widgets.ContextMenu
import ru.hollowhorizon.hollowengine.client.ui.widgets.DoubleClickTracker
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.animation.CurveInterpolation
import ru.hollowhorizon.hollowengine.common.utils.Color
import kotlin.math.abs
import ru.hollowhorizon.hollowengine.generated.Assets

internal const val LaneContentId = "timeline-lane-content"

@Composable
internal fun TimelineLanes(
    controller: TimelineController,
    rows: List<TimelineRow>,
    pxPerSec: Float,
    contentWidth: Float,
    contentHeight: Float,
    viewportHeight: Float,
    rowsHeight: Float,
    visibleTimes: ClosedFloatingPointRange<Float>,
    scroll: UiScrollHandle,
    segmentTransforms: SegmentTransformHost,
    refresh: () -> Unit,
) {
    var menu by remember { mutableStateOf<TimelineMenuState?>(null) }
    val marquee = rememberMarquee(controller, scroll)
    val pan = remember { TimelinePanGesture() }

    fun rowAt(y: Float) = rows.firstOrNull {
        val top = it.y - TimelineRulerHeight
        y >= top && y < top + it.height
    }

    val zoom = remember { TimelineZoomDrag() }
    val band = marquee.bounds()?.takeIf { it.isDrag }
    val hotKeys = band?.let { keysInMarquee(controller, rows, pxPerSec, it).toSet() }.orEmpty()
    val hotSegments = if (band != null && hotKeys.isEmpty()) {
        segmentsInMarquee(controller, rows, pxPerSec, band).mapTo(hashSetOf()) { it.segment }
    } else emptySet()
    val keysRevision = controller.keysRevision
    val drawnRows = visibleRows(rows, scroll.offsetY, viewportHeight)
    val surfaceHeight = maxOf(contentHeight, viewportHeight).coerceAtLeast(1f)
    segmentTransforms.viewport = scroll.viewport
    TrackDopePointer(segmentTransforms)
    DopePointerWrap(segmentTransforms, scroll)
    val files = if (controller.dropFile == null) Modifier else Modifier.dropTarget(
        id = "timeline-files",
        accepts = { item ->
            val file = item.payload as? HollowIdeFileDrag
            file != null && !file.isDirectory && controller.acceptsFile?.invoke(file.path) == true
        },
        onDrop = { item, x, y ->
            val file = item.payload as? HollowIdeFileDrag ?: return@dropTarget false
            val bounds = segmentTransforms.content
            val lane = rowAt(y - bounds.y)?.lane
            controller.dropFile?.invoke(lane, file.path, controller.timelineTimeAt(x - bounds.x, pxPerSec).coerceAtLeast(0f))
            true
        },
    )
    Box(
        id = LaneContentId,
        modifier = Modifier.size(contentWidth.px, surfaceHeight.px).onPlaced { segmentTransforms.content = it }.then(files)
            .input(draggable = true)
            .onPress { event ->
                when {
                    segmentTransforms.click(event.button) -> Unit
                    zoom.begin(event, controller, scroll, event.localX) -> Unit
                    event.isRightButton() || event.isMiddleButton() ||
                        HollowKeys.DRAG_PAN.matchesMouse(event.button, event.modifiers) -> {
                        marquee.finish()
                        pan.begin(event, controller, scroll, 0f)
                    }
                    event.isLeftButton() -> marquee.begin(event)
                    else -> return@onPress
                }
                event.consume()
                refresh()
            }.onDrag { event ->
                when {
                    segmentTransforms.isActive -> segmentTransforms.trackPointer(event.localX)
                    zoom.drag(event, controller, scroll, values = false) -> Unit
                    pan.advance(event) -> scroll.scrollTo(
                        x = pan.scrollX(controller, event),
                        y = (pan.scrollY - event.dragTotalY).coerceAtLeast(0f),
                    )
                    else -> marquee.drag(event)
                }
                event.consume()
                refresh()
            }.onRelease { event ->
                zoom.end()
                if (pan.release() && event.isRightButton()) {
                    val time = controller.timelineTimeAt(pan.pressLocalX, pxPerSec)
                    val row = rowAt(event.localY)
                    if (row != null) menu = TimelineMenuState(event.x, event.y, row.curve, time, row.locked, row.lane)
                }
                marquee.clickedRowY?.let { rowAt(it) }?.let { row ->
                    row.curve?.let { controller.targetTracks.add(it) }
                    if (row.lane?.selectable == true) controller.selectLane(row.lane)
                }
                val band = marquee.finish()
                if (band != null && band.isDrag) {
                    val keys = keysInMarquee(controller, rows, pxPerSec, band)
                    if (keys.isNotEmpty()) controller.select(keys, additive = band.additive)
                    else {
                        val segments = segmentsInMarquee(controller, rows, pxPerSec, band)
                        if (segments.isNotEmpty()) controller.selectSegments(segments, additive = band.additive)
                    }
                }
                refresh()
            },
    ) {
        drawnRows.forEach { row ->
            key(row.id) {
                TimelineLane(
                    row,
                    controller,
                    keysRevision,
                    pxPerSec,
                    contentWidth,
                    visibleTimes,
                    hotKeys,
                    hotSegments,
                    refresh,
                    onSegmentMenu = { event, segment ->
                        // Where on the segment it was clicked, which is where "split here" splits it.
                        val time = controller.timelineTimeAt(event.contentX(), pxPerSec)
                        menu = TimelineMenuState(event.x, event.y, null, time, row.locked, row.lane, segment)
                    },
                ) { event, curve, time ->
                    menu = TimelineMenuState(event.x, event.y, curve, time, row.locked)
                }
            }
        }
        WorkAreaShade(controller, pxPerSec, contentWidth, surfaceHeight)
        MarqueeOverlay(band)
        Playhead(controller, pxPerSec, rowsHeight)
        if (segmentTransforms.isActive) {
            DopeTransformLayer(
                host = segmentTransforms,
                width = contentWidth,
                height = surfaceHeight,
                scrollX = scroll.offsetX,
                scrollY = scroll.offsetY,
                refresh = refresh,
            )
        }
    }

    menu?.let { state ->
        TimelineContextMenu(controller, state, refresh) { menu = null }
    }
}

private fun UiEvent.contentX(): Float = localXInAncestor(LaneContentId) ?: localX

private fun keysInMarquee(
    controller: TimelineController,
    rows: List<TimelineRow>,
    pxPerSec: Float,
    marquee: TimelineMarquee,
): List<Keyframe> = rows.filter { it.kind != TimelineRowKind.SEGMENTS && (!it.locked || it.readOnly) }.flatMap { row ->
    if (row.group != null && (!row.group.isCollapsed || controller.trackSearchQuery.isNotBlank())) return@flatMap emptyList()
    val y = row.y - TimelineRulerHeight + row.height * 0.5f
    row.curves.flatMap { curve -> curve.keyframes.filter { key -> marquee.contains(controller.timeX(key.time, pxPerSec), y) } }
}.distinct()

internal fun segmentsInMarquee(
    controller: TimelineController,
    rows: List<TimelineRow>,
    pxPerSec: Float,
    marquee: TimelineMarquee,
): List<TimelineController.SegmentPick> {
    val left = minOf(marquee.fromX, marquee.toX)
    val right = maxOf(marquee.fromX, marquee.toX)
    val top = minOf(marquee.fromY, marquee.toY)
    val bottom = maxOf(marquee.fromY, marquee.toY)
    val result = ArrayList<TimelineController.SegmentPick>()
    rows.filter { it.kind == TimelineRowKind.SEGMENTS && !it.locked }.forEach { row ->
        val lane = row.lane ?: return@forEach
        val levels = row.levels
        val rowTop = row.y - TimelineRulerHeight
        lane.segments.forEach { segment ->
            val level = levels[segment] ?: 0
            val segLeft = controller.timeX(segment.start, pxPerSec)
            val segRight = segLeft + (segment.length * pxPerSec).coerceAtLeast(2f)
            val segTop = rowTop + level * lane.levelHeight + 2f
            val segBottom = segTop + (lane.levelHeight - 4f)
            if (lane.markers) {
                if (marquee.contains(segLeft, (segTop + segBottom) / 2f)) result += TimelineController.SegmentPick(lane, segment)
                return@forEach
            }
            if (segRight >= left && segLeft <= right && segBottom >= top && segTop <= bottom) {
                result += TimelineController.SegmentPick(lane, segment)
            }
        }
    }
    return result
}

internal class TimelineMenuState(
    val x: Float,
    val y: Float,
    val curve: ChannelCurve?,
    val time: Float,
    val locked: Boolean,
    /** The lane of segments the menu was opened on, whose owner says what it offers. */
    val lane: SegmentLane? = null,
    val segment: TimelineSegment? = null,
)

@Composable
private fun TimelineLane(
    row: TimelineRow,
    controller: TimelineController,
    keysRevision: Int,
    pxPerSec: Float,
    contentWidth: Float,
    visibleTimes: ClosedFloatingPointRange<Float>,
    hotKeys: Set<Keyframe>,
    hotSegments: Set<TimelineSegment>,
    refresh: () -> Unit,
    onSegmentMenu: (UiEvent, TimelineSegment) -> Unit,
    onContextMenu: (UiEvent, ChannelCurve?, Float) -> Unit,
) {
    val top = row.y - TimelineRulerHeight
    val background = when {
        row.kind == TimelineRowKind.GROUP -> TimelineColors.Group
        row.kind == TimelineRowKind.SEGMENTS -> TimelineColors.Row
        row.locked -> Color(0.08f, 0.08f, 0.09f, 1f)
        !row.visible -> Color(0.09f, 0.09f, 0.1f, 1f)
        row.kind == TimelineRowKind.CHANNEL -> TimelineColors.Row
        else -> TimelineColors.Group.mulAlpha(0.65f)
    }
    Box(
        id = "lane-${row.id}",
        modifier = Modifier.position(0.px, top.px).size(contentWidth.px, row.height.px).background(background),
    ) {
        TimelineRowDivider()
        val lane = row.lane
        if (lane != null) {
            SegmentLaneContent(row, lane, controller, pxPerSec, visibleTimes, hotSegments, refresh, onSegmentMenu)
            return@Box
        }
        val curve = row.curve
        val columns = if (curve == null) remember(keysRevision, row.groupCurves, visibleTimes) {
            row.keyColumns(visibleTimes, controller.dragDriver)
        } else null
        val keys = columns?.map { it.first() } ?: visibleKeys(row, visibleTimes.start, visibleTimes.endInclusive)
        if (curve != null) {
            if (curve.spec.isToggle) ToggleIntervals(controller, row, curve, pxPerSec, visibleTimes)
            else KeyConnections(controller, row, curve, pxPerSec, visibleTimes)
        }
        keys.forEachIndexed { index, keyframe ->
            val leftHalfWidth = keyHitWidth(keys.getOrNull(index - 1)?.let { keyframe.time - it.time }, pxPerSec)
            val rightHalfWidth = keyHitWidth(keys.getOrNull(index + 1)?.let { it.time - keyframe.time }, pxPerSec)
            key(keyframe) {
                TimelineKeyframe(
                    keyframe, keysRevision, keys, curve, row, controller, pxPerSec,
                    leftHalfWidth, rightHalfWidth, keyframe in hotKeys, refresh, onContextMenu, columns?.get(index),
                )
            }
        }
    }
}

@Composable
private fun TimelineKeyframe(
    keyframe: Keyframe,
    keysRevision: Int,
    keys: List<Keyframe>,
    curve: ChannelCurve?,
    row: TimelineRow,
    controller: TimelineController,
    pxPerSec: Float,
    leftHalfWidth: Float,
    rightHalfWidth: Float,
    preview: Boolean,
    refresh: () -> Unit,
    onContextMenu: (UiEvent, ChannelCurve?, Float) -> Unit,
    column: List<Keyframe>?,
) {
    if (keysRevision < 0) return
    val selected = column?.all(controller::isSelected) ?: controller.isSelected(keyframe)
    val color = keyframeColor(row.color?.timelineTint() ?: TimelineColors.Blue, selected, row.visible)
    val halfSize = TimelineKeyframeSize * 0.5f
    val x = controller.timeX(keyframe.time, pxPerSec) - leftHalfWidth
    val y = row.height * 0.5f - halfSize
    val press = remember { KeyPressGesture() }
    val clicks = remember { DoubleClickTracker() }
    Box(
        id = if (column == null) "key-${System.identityHashCode(curve)}-${System.identityHashCode(keyframe)}"
            else "summary-${row.id}-${System.identityHashCode(keyframe)}",
        tags = buildList {
            add(if (column == null) "timeline-keyframe" else "timeline-summary-key")
            if (preview) add("marquee-hit")
            if (selected) add("selected")
            if (row.locked) add("locked")
        },
        modifier = Modifier.position(x.px, y.px).size((leftHalfWidth + rightHalfWidth).px, TimelineKeyframeSize.px)
            .cursor(if (row.locked) UiCursorShape.DEFAULT else UiCursorShape.MOVE).onPress { event ->
                if (row.locked && !row.readOnly) return@onPress
                if (event.isRightButton()) {
                    if (!selected) controller.select(column ?: listOf(keyframe), additive = false)
                    onContextMenu(event, curve, keyframe.time)
                    event.consume()
                    refresh()
                    return@onPress
                }
                if (!event.isLeftButton()) return@onPress
                event.consume()
                if (row.readOnly) {
                    if (column != null) controller.select(column, event.isAdditiveSelection())
                    else controller.selectStacked(keyframe, stackedOnLane(keys, keyframe, pxPerSec), event.isAdditiveSelection())
                    refresh()
                    return@onPress
                }
                press.begin(keyframe, event.modifiers, controller, column) { stackedOnLane(keys, keyframe, pxPerSec) }
                if (curve != null && event.modifiers == 0 && clicks.isDoubleClick(keyframe)) controller.cycleKeyValue(curve, keyframe)
                refresh()
            }.onDrag { event ->
                if (row.locked) return@onDrag
                press.drag(event, controller, keyframe, curve = false)
                if (!controller.isDragDriver(keyframe)) return@onDrag
                val focus = controller.dragFocusKeyframe ?: return@onDrag
                val origin = controller.dragStartTimes?.get(focus) ?: focus.time
                val delta = timelineTimeDelta(event.dragTotalX, pxPerSec)
                controller.applyKeyframeDrag(snapTimelineTime(origin + delta) - origin)
                event.consume()
                refresh()
            }.onRelease {
                if (row.locked) return@onRelease
                press.release(controller, keyframe)
                refresh()
            },
    ) {
        Box(
            tags = listOf("timeline-keyframe-visual"),
            modifier = Modifier.position((leftHalfWidth - halfSize).px, 0.px)
                .size(TimelineKeyframeSize.px, TimelineKeyframeSize.px).shape(TimelineDiamondShape)
                .then(if (column == null || selected || preview) Modifier.shapeFill(color) else Modifier.shapeStroke(color, 1.3f.px))
                .inputTransparent(),
        )
    }
}

private fun stackedOnLane(keys: List<Keyframe>, pressed: Keyframe, pxPerSec: Float): List<Keyframe> =
    keys.filter { abs(it.time - pressed.time) * pxPerSec <= TimelineKeyframeSize * 0.5f }

internal class KeyPressGesture {
    private var column: List<Keyframe>? = null
    private var pendingClone = false
    private var dragging = false

    fun begin(
        keyframe: Keyframe,
        modifiers: Int,
        controller: TimelineController,
        column: List<Keyframe>? = null,
        stacked: () -> List<Keyframe>,
    ) {
        this.column = column
        dragging = false
        pendingClone = modifiers and GLFW.GLFW_MOD_CONTROL != 0
        if (pendingClone) return
        val additive = modifiers and GLFW.GLFW_MOD_SHIFT != 0
        when {
            column == null -> controller.selectStacked(keyframe, stacked(), additive)
            additive -> controller.toggleSelection(column)
            !column.all(controller::isSelected) -> controller.select(column, additive = false)
        }
    }

    fun drag(event: UiEvent, controller: TimelineController, keyframe: Keyframe, curve: Boolean) {
        if (dragging) return
        if (pendingClone) {
            if (abs(event.dragTotalX) <= MinDragUnit && abs(event.dragTotalY) <= MinDragUnit) return
            val source = column ?: listOf(keyframe)
            if (!source.all(controller::isSelected)) controller.select(source, additive = false)
            if (!controller.beginCloneDrag(keyframe, withValues = curve)) return
            pendingClone = false
            dragging = true
            return
        }
        if (curve) controller.beginCurveDrag(keyframe) else controller.beginKeyframeDrag(keyframe)
        dragging = true
    }

    fun release(controller: TimelineController, keyframe: Keyframe) {
        if (dragging) {
            controller.endKeyframeDrag()
        } else if (pendingClone) {
            controller.toggleSelection(column ?: listOf(keyframe))
        }
        column = null
        pendingClone = false
        dragging = false
    }
}

internal fun keyframeColor(base: Color, selected: Boolean, visible: Boolean): Color {
    val lifted = if (selected) base.interpolate(Color.WHITE, 0.45f) else base
    return lifted.mulAlpha(if (visible) 1f else 0.4f)
}

@Composable
private fun ToggleIntervals(
    controller: TimelineController, row: TimelineRow, curve: ChannelCurve, pxPerSec: Float, visible: ClosedFloatingPointRange<Float>,
) {
    val keys = curve.keyframes
    val color = row.color?.timelineTint() ?: TimelineColors.Accent
    keys.forEachIndexed { index, key ->
        if (key.value < 0.5f) return@forEachIndexed
        val start = maxOf(visible.start, if (index == 0) 0f else key.time)
        val end = minOf(visible.endInclusive, keys.getOrNull(index + 1)?.time ?: controller.workAreaEnd)
        if (end > start) Box(modifier = Modifier.position(controller.timeX(start, pxPerSec).px, 3.px)
            .size(((end - start) * pxPerSec).px, (row.height - 6f).px)
            .background(color.mulAlpha(if (row.visible) 0.32f else 0.12f)).borderRadius(2f).inputTransparent())
    }
}

@Composable
private fun KeyConnections(
    controller: TimelineController, row: TimelineRow, curve: ChannelCurve, pxPerSec: Float,
    visible: ClosedFloatingPointRange<Float>,
) {
    val color = row.color?.timelineTint() ?: TimelineColors.Blue
    val keys = curve.ordered()
    for (index in 0 until keys.lastIndex) {
        val first = keys[index]
        val second = keys[index + 1]
        if (first.time > visible.endInclusive) break
        if (second.time < visible.start || !curve.flatBetween(keys, index)) continue
        val start = maxOf(visible.start, first.time)
        val width = (minOf(visible.endInclusive, second.time) - start) * pxPerSec
        if (width <= 1f) continue
        Box(modifier = Modifier.position(controller.timeX(start, pxPerSec).px, (row.height / 2f - 1f).px)
            .size(width.px, 2.px).background(color.mulAlpha(if (row.visible) 0.65f else 0.2f)).inputTransparent())
    }
}

internal fun ChannelCurve.flatBetween(keys: List<Keyframe>, index: Int): Boolean {
    val a = keys[index]
    val b = keys[index + 1]
    if (a.discrete != null || b.discrete != null) return a.discrete == b.discrete
    if (a.value != b.value) return false
    if (!spec.supportsCurveEditor || a.interpolation != CurveInterpolation.BEZIER) return true
    return tangentsAt(keys, index).outgoing.value == 0f && tangentsAt(keys, index + 1).incoming.value == 0f
}

/** Darkens the time the playback never reaches: before zero and past the end of the work area. */
@Composable
internal fun WorkAreaShade(controller: TimelineController, pxPerSec: Float, contentWidth: Float, height: Float) {
    val shadeHeight = height.coerceAtLeast(1f).px
    Box(
        modifier = Modifier.position(0.px, 0.px).size(controller.timeX(0f, pxPerSec).px, shadeHeight)
            .background(OutsideWorkArea).inputTransparent(),
    )
    val x = controller.timeX(controller.workAreaEnd, pxPerSec)
    if (x >= contentWidth) return
    Box(
        modifier = Modifier.position(x.px, 0.px).size((contentWidth - x).px, shadeHeight).background(OutsideWorkArea)
            .inputTransparent(),
    )
}

private val OutsideWorkArea = Color(0f, 0f, 0f, 0.38f)

@Composable
internal fun TimelineContextMenu(
    controller: TimelineController,
    state: TimelineMenuState,
    refresh: () -> Unit,
    onClose: () -> Unit,
) {
    var presetCategory by remember { mutableStateOf<String?>(null) }
    var showPresets by remember { mutableStateOf(false) }
    val hasSelection = controller.selectedKeyframes.isNotEmpty()
    val hasCurveSelection = controller.canEditSelectedCurves

    val laneItems = remember(state) {
        if (state.locked) emptyList() else state.lane?.menu?.invoke(state.time, state.segment).orEmpty()
    }
    val items = buildList list@{
        if (state.locked) {
            if (state.curve != null && hasSelection) {
                add(UiDropdownItem(TimelineLang.COPY_SELECTED.lang, mark = UiMenuParts.icon(CopyIcon)) {
                    controller.copySelectedKeyframes()
                    refresh()
                })
            }
            return@list
        }
        if (state.lane != null) {
            addAll(laneItems)
            return@list
        }
        if (showPresets && presetCategory != null) {
            addAll(CurvePresets.of(presetCategory!!).map { preset ->
                UiDropdownItem(preset.name) {
                    controller.applyPreset(preset)
                    refresh()
                }
            })
            return@list
        }

        if (showPresets) {
            addAll(CurvePresets.categories.map { category ->
                UiDropdownItem(category, closeOnClick = false) { presetCategory = category }
            })
            return@list
        }

        if (hasSelection) controller.keyMenuItems?.let { addAll(it()) }
        val curve = state.curve
        if (curve != null) {
            add(UiDropdownItem(TimelineLang.ADD_KEYFRAME.lang, mark = UiMenuParts.icon(PulseIcon)) {
                val property = controller.propertyOf(curve)
                if (property != null && property.type is DiscretePropertyType) {
                    controller.addKeyframes(property, state.time)
                } else controller.edit(TimelineEdits.ADD_KEY) {
                    controller.setKey(curve, state.time, curve.valueAt(state.time, 0f))
                }
                refresh()
            })
        }

        add(
            UiDropdownItem(
                TimelineLang.CURVE_PRESET.lang, mark = UiMenuParts.icon(PresetIcon),
                enabled = hasCurveSelection, closeOnClick = false
            ) { showPresets = true })
        add(
            UiDropdownItem(
                TimelineLang.SMOOTH_SELECTED.lang,
                mark = UiMenuParts.icon(GraphIcon),
                enabled = hasCurveSelection
            ) {
                controller.smoothSelectedKeyframes()
                refresh()
            })
        add(
            UiDropdownItem(
                TimelineLang.COPY_SELECTED.lang,
                mark = UiMenuParts.icon(CopyIcon),
                enabled = hasSelection
            ) {
                controller.copySelectedKeyframes()
                refresh()
            })
        add(
            UiDropdownItem(
                TimelineLang.CUT_SELECTED.lang,
                mark = UiMenuParts.icon(CutIcon),
                enabled = hasSelection
            ) {
                controller.cutSelectedKeyframes()
                refresh()
            })
        add(
            UiDropdownItem(
                TimelineLang.PASTE.lang,
                mark = UiMenuParts.icon(PasteIcon),
                enabled = controller.canPasteTo(curve)
            ) {
                controller.pasteKeyframes(state.time, curve)
                refresh()
            })
        add(
            UiDropdownItem(
                TimelineLang.DELETE_SELECTED.lang,
                mark = UiMenuParts.icon(RemoveIcon),
                enabled = hasSelection
            ) {
                controller.deleteSelectedKeyframes()
                refresh()
            })
    }.ifEmpty {
        onClose()
        return
    }

    val picker = items.singleOrNull()?.takeIf { it.childSearch != null && !it.children.isNullOrEmpty() }
    ContextMenu(
        id = "cutscene-timeline-menu",
        anchorBounds = UiRect(state.x, state.y, 0f, 0f),
        items = picker?.children ?: items,
        search = picker?.childSearch,
        onExpandedChange = { open -> if (!open) onClose() },
    )
}

private const val PulseIcon = Assets.Hollowengine.Textures.Gui.Icons.Timeline.KEY_ADD_ID
private const val GraphIcon = Assets.Hollowengine.Textures.Gui.Icons.Timeline.SMOOTH_ID
private const val PresetIcon = Assets.Hollowengine.Textures.Gui.Icons.Timeline.PRESET_ID
private const val RemoveIcon = Assets.Hollowengine.Textures.Gui.Icons.Timeline.DELETE_ID
private const val CopyIcon = Assets.Hollowengine.Textures.Gui.Icons.Timeline.COPY_ID
private const val CutIcon = Assets.Hollowengine.Textures.Gui.Icons.Timeline.CUT_ID
private const val PasteIcon = Assets.Hollowengine.Textures.Gui.Icons.Timeline.PASTE_ID

@Composable
private fun TrackDopePointer(host: SegmentTransformHost) {
    val pointer = LocalPointer.current
    SideEffect {
        host.pointerX = pointer.x
        host.pointerY = pointer.y
    }
}

@Composable
private fun DopePointerWrap(host: SegmentTransformHost, scroll: UiScrollHandle) {
    val wrap = LocalUiPointerWrap.current ?: return
    val active = host.isActive
    DisposableEffect(active) {
        if (active) wrap.hold(scroll.viewport, host.pointerX, host.pointerY, host.onWrap)
        onDispose { wrap.release(host.onWrap) }
    }
}

@Composable
private fun DopeTransformLayer(
    host: SegmentTransformHost,
    width: Float,
    height: Float,
    scrollX: Float,
    scrollY: Float,
    refresh: () -> Unit,
) {
    val pivotX = host.scalePivotX
    val pointerX = host.currentPointerContentX
    Box(
        id = "timeline-dope-transform",
        modifier = Modifier.position(0.px, 0.px).size(width.px, height.coerceAtLeast(1f).px)
            .input(hoverable = true, clickable = true).onHover { event ->
                host.move(event.localX)
                refresh()
            }.onPress { event ->
                host.click(event.button)
                event.consume()
                refresh()
            }.drawBehind(key = listOf(pivotX, pointerX, host.activeMode, height)) {
                if (pivotX != null) {
                    val line = GenericShape {
                        moveTo(pivotX, 0f)
                        lineTo(pivotX, height.coerceAtLeast(1f))
                    }
                    drawShape(line, UiPaint.Color(TimelineColors.Muted.mulAlpha(0.6f)), UiDrawStyle.Stroke(1f))
                }
            },
    ) {
        host.readoutText()?.let { badge ->
            Text(
                badge,
                modifier = Modifier.position((scrollX + 8f).px, (scrollY + 6f).px).padding(6.px, 2.px)
                    .background(Color(0.08f, 0.09f, 0.12f, 0.9f)).border(1.px, TimelineColors.Accent, radius = 3f)
                    .fontSize(9f).foreground(TimelineColors.Text).inputTransparent(),
            )
        }
    }
}
