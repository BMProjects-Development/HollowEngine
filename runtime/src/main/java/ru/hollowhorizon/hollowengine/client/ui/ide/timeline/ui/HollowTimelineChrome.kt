package ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui

import androidx.compose.runtime.*
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.docking.DockTags
import ru.hollowhorizon.hollowengine.client.ui.docking.LocalDockPanelTitle
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollHandle
import ru.hollowhorizon.hollowengine.client.ui.style.UiTextOverflow
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import kotlin.math.abs

/** The stylesheet of the timeline window's chrome; lanes and keys are drawn from [TimelineColors]. */
internal const val TimelineStylesheet = "hollowengine:ui/styles/timeline.hss"

/** The icons of the timeline, one family drawn for it. */
internal object TimelineIcons {
    private const val ROOT = "hollowengine:textures/gui/icons/timeline/"

    const val PLAY = ROOT + "play.svg"
    const val PAUSE = ROOT + "pause.svg"
    const val TO_START = ROOT + "to_start.svg"
    const val TO_END = ROOT + "to_end.svg"
    const val PREV_KEY = ROOT + "prev_key.svg"
    const val NEXT_KEY = ROOT + "next_key.svg"
    const val ZOOM_IN = ROOT + "zoom_in.svg"
    const val SNAP = ROOT + "snap.svg"
    const val FILTER = ROOT + "filter.svg"
    const val ZOOM_OUT = ROOT + "zoom_out.svg"
    const val MORE = ROOT + "more.svg"
    const val DOPE_SHEET = ROOT + "dope_sheet.svg"
    const val CURVES = ROOT + "curves.svg"
    const val HANDLES = ROOT + "handles.svg"
    const val FRAME = ROOT + "frame.svg"
    const val CAPTURE = ROOT + "capture.svg"
    const val RECORD = ROOT + "record.svg"
    const val EYE = ROOT + "eye.svg"
    const val EYE_OFF = ROOT + "eye_off.svg"
    const val LOCK = ROOT + "lock.svg"
    const val LOCK_OPEN = ROOT + "lock_open.svg"
    const val PIN = ROOT + "pin.svg"
    const val CLOSE = ROOT + "close.svg"
    const val DELETE = ROOT + "delete.svg"
    const val SMOOTH = ROOT + "smooth.svg"
    const val FILM = ROOT + "film.svg"
    const val SAVE = ROOT + "save.svg"
    const val LOAD = ROOT + "load.svg"
}

/**
 * Which of the shared timeline controls make sense for what is being edited.
 */
class TimelineFeatures(
    val capture: Boolean = true,
    val storage: Boolean = true,
    val cameraPreview: Boolean = true,
    /** Play, pause and the jumps to either end; a curve with no clock has no use for them. */
    val playback: Boolean = true,
    /** Auto-keying, for an owner that turns edits into keys while [TimelineController.isRecording] is on. */
    val record: Boolean = false,
    val readOnly: Boolean = false,
)

@Composable
internal fun TimelineToolbar(
    controller: TimelineController,
    onCapture: () -> Unit,
    onSave: () -> Unit,
    onLoad: () -> Unit,
    refresh: () -> Unit,
    features: TimelineFeatures = TimelineFeatures(),
    toolbarCenter: HollowUiContent? = null,
    showControls: Boolean = true,
) {
    var menuOpen by remember { mutableStateOf(false) }
    var snapOpen by remember { mutableStateOf(false) }
    var snapAnchor by remember { mutableStateOf(UiRect.Zero) }
    var menuAnchor by remember { mutableStateOf(UiRect.Zero) }

    val parked = LocalDockPanelTitle.current
    Row(
        id = parked?.headerId ?: "cutscene-timeline-toolbar",
        tags = listOf("timeline-toolbar"),
        modifier = parked?.dragHandle,
    ) {
        parked?.let { panel ->
            panel.icon?.let { icon -> Image(icon, tags = listOf(DockTags.PinnedHeaderIcon)) }
            Text(panel.title, tags = listOf(DockTags.PinnedHeaderLabel), modifier = Modifier.textWrap(false))
            if (showControls) TimelineSeparator()
        }
        if (!showControls) {
            Box(modifier = Modifier.size(0.px, 1.px).grow(1f))
            toolbarCenter?.invoke()
            return@Row
        }
        if (features.playback) {
            TimelineButton(
                TimelineIcons.TO_START,
                "timeline-start",
                HollowKeys.TO_START.hint(TimelineLang.TO_START.lang)
            ) {
                controller.isPlaying = false
                controller.applyCurrentTime(0f)
                refresh()
            }
            TimelineButton(
                TimelineIcons.PREV_KEY,
                "timeline-prev-key",
                HollowKeys.PREVIOUS_KEY.hint(TimelineLang.PREV_KEY.lang)
            ) {
                if (controller.jumpToKey(-1)) refresh()
            }
            TimelineButton(
                if (controller.isPlaying) TimelineIcons.PAUSE else TimelineIcons.PLAY,
                "timeline-play",
                HollowKeys.PLAY.hint(TimelineLang.PLAY.lang),
                active = controller.isPlaying,
            ) {
                controller.togglePlayback()
                refresh()
            }
            TimelineButton(
                TimelineIcons.NEXT_KEY,
                "timeline-next-key",
                HollowKeys.NEXT_KEY.hint(TimelineLang.NEXT_KEY.lang)
            ) {
                if (controller.jumpToKey(1)) refresh()
            }
            TimelineButton(TimelineIcons.TO_END, "timeline-end", TimelineLang.TO_END.lang) {
                controller.isPlaying = false
                controller.applyCurrentTime(controller.workAreaEnd)
                refresh()
            }
            TimeField(controller, refresh)
            TimelineSeparator()
        }

        TimelineButton(
            TimelineIcons.DOPE_SHEET,
            "timeline-view-dope",
            TimelineLang.VIEW_DOPE_SHEET.lang,
            active = controller.viewMode == TimelineViewMode.DOPE_SHEET,
        ) {
            controller.viewMode = TimelineViewMode.DOPE_SHEET
            refresh()
        }
        TimelineButton(
            TimelineIcons.CURVES,
            "timeline-view-curves",
            TimelineLang.VIEW_CURVES.lang,
            active = controller.viewMode == TimelineViewMode.CURVES,
        ) {
            controller.enterCurveView()
            refresh()
        }
        if (controller.viewMode == TimelineViewMode.CURVES) TimelineButton(
            TimelineIcons.HANDLES,
            "timeline-curve-handles",
            TimelineLang.CURVE_HANDLES.lang,
            active = CurveHandleDisplay.all,
        ) {
            CurveHandleDisplay.all = !CurveHandleDisplay.all
            refresh()
        }

        Box(modifier = Modifier.size(0.px, 1.px).grow(1f))
        if (toolbarCenter != null) {
            toolbarCenter()
            TimelineSeparator()
        }

        if (features.record && !features.readOnly) {
            TimelineButton(
                TimelineIcons.RECORD,
                "timeline-record",
                TimelineLang.RECORD.lang,
                active = controller.isRecording,
                tags = listOf("danger"),
            ) {
                controller.isRecording = !controller.isRecording
                refresh()
            }
        }
        if (features.capture && !features.readOnly) {
            TimelineButton(TimelineIcons.CAPTURE, "timeline-capture", TimelineLang.CAPTURE_KEYFRAME.lang) {
                onCapture()
                refresh()
            }
        }
        if ((features.record || features.capture) && !features.readOnly) TimelineSeparator()

        val curves = controller.viewMode == TimelineViewMode.CURVES
        TrackSearchField(controller, refresh)
        TimelineSeparator()
        TimelineButton(
            TimelineIcons.FRAME,
            "timeline-frame",
            (if (curves) TimelineLang.FRAME_CURVES else TimelineLang.FRAME_TIME).lang,
        ) {
            if (curves) controller.frameCurves()
            controller.requestFrameTime()
            refresh()
        }
        TimelineButton(TimelineIcons.SNAP, "timeline-snap", snapTooltip(), active = TimelineSnap.enabled) {
            TimelineSnap.enabled = !TimelineSnap.enabled
        }
        SnapFpsField()
        TimelineButton(TimelineIcons.ZOOM_OUT, "timeline-zoom-out", TimelineLang.ZOOM_OUT.lang) {
            zoomAroundCenter(controller, 1f / TimelineZoomButtonFactor)
            refresh()
        }
        TimelineButton(TimelineIcons.ZOOM_IN, "timeline-zoom-in", TimelineLang.ZOOM_IN.lang) {
            zoomAroundCenter(controller, TimelineZoomButtonFactor)
            refresh()
        }

        val overflowItems = buildList {
            if (!features.readOnly) {
                add(
                    UiDropdownItem(
                        TimelineLang.DELETE_SELECTED.lang,
                        mark = UiMenuParts.icon(TimelineIcons.DELETE),
                        enabled = controller.selectedKeyframes.isNotEmpty(),
                        tail = UiMenuParts.shortcut(HollowKeys.DELETE.shortcut),
                    ) {
                        controller.deleteSelectedKeyframes()
                        refresh()
                    },
                )
                add(
                    UiDropdownItem(
                        TimelineLang.SMOOTH_SELECTED.lang,
                        mark = UiMenuParts.icon(TimelineIcons.SMOOTH),
                        enabled = controller.canEditSelectedCurves,
                        tail = UiMenuParts.shortcut(HollowKeys.SMOOTH_KEYS.shortcut),
                    ) {
                        controller.smoothSelectedKeyframes()
                        refresh()
                    },
                )
                if (menuOpen) controller.keyMenuItems?.let { addAll(it()) }
            }
            if (features.cameraPreview) {
                add(
                    UiDropdownItem(
                        if (controller.isCameraPreviewEnabled) TimelineLang.CAMERA_PREVIEW_ON.lang
                        else TimelineLang.CAMERA_PREVIEW_OFF.lang,
                        mark = UiMenuParts.icon(TimelineIcons.FILM),
                        closeOnClick = false,
                        separatorBefore = isNotEmpty(),
                    ) {
                        controller.applyCameraPreviewEnabled(!controller.isCameraPreviewEnabled)
                        refresh()
                    },
                )
            }
            if (features.storage && !features.readOnly) {
                add(
                    UiDropdownItem(
                        TimelineLang.SAVE.lang,
                        mark = UiMenuParts.icon(TimelineIcons.SAVE),
                        separatorBefore = isNotEmpty(),
                    ) { onSave() },
                )
                add(
                    UiDropdownItem(
                        TimelineLang.LOAD.lang,
                        mark = UiMenuParts.icon(TimelineIcons.LOAD),
                    ) { onLoad() },
                )
            }
        }
        if (overflowItems.isNotEmpty()) {
            Box(modifier = Modifier.onPlaced { menuAnchor = it }) {
                TimelineButton(TimelineIcons.MORE, "timeline-overflow", TimelineLang.MORE.lang, active = menuOpen) {
                    menuOpen = !menuOpen
                }
            }
            if (menuOpen) ContextMenu(
                id = "timeline-overflow-menu",
                anchorBounds = menuAnchor,
                alignment = OverflowMenuAlignment,
                onExpandedChange = { if (!it) menuOpen = false },
                items = overflowItems,
            )
        }
    }
}

private fun snapTooltip(): String = HollowKeys.FREE_MOVE.hint(TimelineLang.SNAP.lang)

/** How many frames a second the timeline snaps to, dragged or typed in. */
@Composable
private fun SnapFpsField() {
    NumberField(
        value = TimelineSnap.fps.toDouble(),
        id = "timeline-snap-fps",
        whole = true,
        min = 1.0,
        max = TimelineSnap.MaxFps.toDouble(),
        tags = listOfNotNull("timeline-snap-fps", "off".takeUnless { TimelineSnap.enabled }),
        modifier = Modifier.tooltipOnHover(TimelineLang.SNAP_FPS.lang),
    ) { TimelineSnap.fps = it.toInt() }
    Text(TimelineLang.SNAP_UNIT.lang, tags = listOf("timeline-duration"))
}

/** Inline track filter field in the 22px toolbar; pinned tracks stay visible even when they do not match. */
@Composable
private fun TrackSearchField(controller: TimelineController, refresh: () -> Unit) {
    TextField(
        value = controller.trackSearchQuery,
        id = "timeline-track-search",
        placeholder = TimelineLang.TRACKS_SEARCH.lang,
        fontSize = 9f,
        tags = listOf("timeline-track-search"),
        modifier = Modifier.tooltipOnHover(TimelineLang.TRACKS_SEARCH_HINT.lang),
        onChange = { next ->
            controller.trackSearchQuery = next
            refresh()
        },
    )
}

/** Where the playhead is, as a field: typing a time jumps there. */
@Composable
private fun TimeField(controller: TimelineController, refresh: () -> Unit) {
    TextField(
        value = formatSeconds(controller.currentTime),
        id = "timeline-time",
        fontSize = 9f,
        filter = UiTextInputFilter.DECIMAL,
        tags = listOf("timeline-time"),
        modifier = Modifier.tooltipOnHover(TimelineLang.TIME_HINT.lang),
        onChange = { typed ->
            val time = typed.toFloatOrNull() ?: return@TextField
            if (abs(time - controller.currentTime) < TimeFieldEpsilon) return@TextField
            controller.isPlaying = false
            controller.applyCurrentTime(time)
            refresh()
        },
    )
    Text("/ " + formatSeconds(controller.workAreaEnd), tags = listOf("timeline-duration"))
}

private const val TimeFieldEpsilon = 0.005f

/** A flat button of the bar, the way the IDE toolbar draws them. */
@Composable
private fun TimelineButton(
    icon: String,
    id: String,
    tooltip: String,
    active: Boolean = false,
    tags: List<String> = emptyList(),
    onClick: () -> Unit,
) = IconButton(icon, tooltip, id = id, active = active, tags = tags, onClick = onClick)

@Composable
internal fun TimelineHeaders(
    controller: TimelineController,
    rows: List<TimelineRow>,
    scroll: UiScrollHandle,
    viewportHeight: Float,
    contentHeight: Float,
    trackScroll: UiScrollHandle,
    refresh: () -> Unit,
    readOnly: Boolean = false,
) {
    val width = controller.headerWidth
    val labelWidth = maxOf(width, rows.maxOfOrNull { headerLabelWidth(it) } ?: width)
    var menu by remember { mutableStateOf<TrackMenu?>(null) }
    val ownsVerticalScroll = scroll === trackScroll
    val drawnRows = visibleRows(rows, trackScroll.offsetY, viewportHeight)
    val selectedKeys = remember(controller.selectedKeyframes.toList()) { controller.selectedKeyframes.toSet() }

    Column(
        id = "timeline-headers",
        modifier = Modifier.size(width.px, 100.percent),
    ) {
        // Corner cell, level with the ruler so the rows below line up with the lanes.
        Box(
            tags = listOf("timeline-corner"),
            modifier = Modifier.size(width.px, TimelineRulerHeight.px),
        ) {
            val listing = controller.listing
            val scopeLabel = listing?.scopes
                ?.firstOrNull { it.id == listing.activeScope && it.id != TrackListing.ALL_SCOPE }
                ?.labelKey?.lang
            val title = scopeLabel ?: TimelineLang.TRACKS.lang
            Text(title, tags = listOf("timeline-corner-label"), modifier = Modifier.align(vertical = UiAlign.CENTER))
            if (listing != null) {
                TrackListingButton(controller, listing, refresh, Modifier.align(horizontal = UiAlign.END, vertical = UiAlign.CENTER))
            }
        }
        val overflows = labelWidth > width + 1f
        Box(
            tags = listOf("timeline-scroll"),
            modifier = Modifier.size(width.px, 0.px).grow(1f).clip().scrollable(
                state = scroll,
                vertical = ownsVerticalScroll,
                horizontal = overflows,
                hasHorizontalScrollbar = overflows,
            ).onScroll { event -> scrollTrackList(event, trackScroll, scroll) },
        ) {
            Box(
                modifier = Modifier.position(0.px, if (ownsVerticalScroll) 0.px else (-trackScroll.offsetY).px)
                    .size(labelWidth.px, contentHeight.coerceAtLeast(1f).px),
            ) {
                drawnRows.forEach { row ->
                    key(row.id) {
                        TimelineHeaderRow(row, controller, selectedKeys, labelWidth, refresh, readOnly) { event ->
                            if (!readOnly) menu = TrackMenu(event.x, event.y, row)
                        }
                    }
                }
            }
        }
    }

    menu?.let { open ->
        ContextMenu(
            id = "timeline-track-menu",
            anchorBounds = UiRect(open.x, open.y, 0f, 0f),
            alignment = UiPopupAlignment.Cursor,
            items = trackMenu(controller, open.row, refresh),
            onExpandedChange = { if (!it) menu = null },
        )
    }
}

/** The menu by the track list's title: scopes, selection filter, and unpinning. */
@Composable
private fun TrackListingButton(
    controller: TimelineController,
    listing: TrackListing,
    refresh: () -> Unit,
    modifier: Modifier,
) {
    var open by remember { mutableStateOf(false) }
    var anchor by remember { mutableStateOf(UiRect.Zero) }
    val filtered = listing.onlySelected || controller.onlyKeyed || controller.onlyAtPlayhead ||
        listing.activeScope != TrackListing.ALL_SCOPE ||
        controller.hasPinnedTracks ||
        controller.trackSearchQuery.isNotBlank()
    Box(modifier = modifier.onPlaced { anchor = it }) {
        TimelineButton(
            TimelineIcons.FILTER,
            "timeline-track-listing",
            TimelineLang.TRACKS_LISTING.lang,
            active = filtered,
            tags = listOf("timeline-corner-button"),
        ) { open = !open }
    }
    if (open) ContextMenu(
        id = "timeline-track-listing-menu",
        anchorBounds = anchor,
        onExpandedChange = { if (!it) open = false },
        items = buildList {
            if (listing.scopes.isNotEmpty()) {
                listing.scopes.forEach { scope ->
                    add(
                        UiDropdownItem(
                            scope.labelKey.lang,
                            mark = UiMenuParts.radio(listing.activeScope == scope.id),
                        ) {
                            listing.activeScope = scope.id
                            refresh()
                        },
                    )
                }
            }
            if (controller.lanes.isNotEmpty()) {
                controller.lanes.forEachIndexed { index, lane ->
                    add(
                        UiDropdownItem(
                            lane.nameState,
                            mark = UiMenuParts.check(lane.isListed),
                            separatorBefore = index == 0 && isNotEmpty(),
                        ) {
                            lane.isListed = !lane.isListed
                            refresh()
                        },
                    )
                }
            }
            add(
                UiDropdownItem(
                    TimelineLang.TRACKS_ONLY_SELECTED.lang,
                    mark = UiMenuParts.check(listing.onlySelected),
                    separatorBefore = isNotEmpty(),
                ) {
                    listing.onlySelected = !listing.onlySelected
                    refresh()
                },
            )
            add(UiDropdownItem(TimelineLang.TRACKS_ONLY_KEYED.lang, mark = UiMenuParts.check(controller.onlyKeyed)) {
                controller.onlyKeyed = !controller.onlyKeyed
                refresh()
            })
            add(UiDropdownItem(TimelineLang.TRACKS_ONLY_AT_PLAYHEAD.lang, mark = UiMenuParts.check(controller.onlyAtPlayhead)) {
                controller.onlyAtPlayhead = !controller.onlyAtPlayhead
                refresh()
            })
            add(UiDropdownItem(TimelineLang.TRACKS_SHOW_ALL.lang, separatorBefore = true) {
                listing.showAll()
                refresh()
            })
            add(UiDropdownItem(TimelineLang.TRACKS_HIDE_UNSELECTED.lang) {
                listing.hideUnselected()
                refresh()
            })
            if (controller.hasPinnedTracks) {
                add(UiDropdownItem(TimelineLang.TRACKS_UNPIN_ALL.lang, mark = UiMenuParts.icon(TimelineIcons.PIN), separatorBefore = true) {
                    controller.unpinAll()
                    refresh()
                })
            }
        },
    )
}

/** Room at the end of a track row, so the list's scrollbar does not sit on the row's buttons. */
private const val TrackRowEndPadding = 9f

private class TrackMenu(val x: Float, val y: Float, val row: TimelineRow)

private fun headerLabelWidth(row: TimelineRow): Float =
    if (row.lane?.headerControls != null) TimelineMinHeaderWidth
    else 8f + row.depth * 10f + row.label.length * 5.2f + headerControlsWidth(row)

private fun headerControlsWidth(row: TimelineRow): Float = when (row.kind) {
    TimelineRowKind.SEGMENTS -> 36f
    else -> 74f
}

@Composable
private fun TimelineHeaderRow(
    row: TimelineRow,
    controller: TimelineController,
    selectedKeys: Set<Keyframe>,
    width: Float,
    refresh: () -> Unit,
    readOnly: Boolean,
    onMenu: (UiEvent) -> Unit,
) {
    val top = row.y - TimelineRulerHeight
    val isCurveView = controller.viewMode == TimelineViewMode.CURVES
    val rowCurves = if (isCurveView) row.curves.filter { it.spec.supportsCurveEditor } else row.curves
    val isFocused = if (isCurveView) rowCurves.isNotEmpty() && rowCurves.all { controller.isFocused(it) }
    else row.curve != null && (row.curve in controller.targetTracks ||
        row.curve.keyframes.let { it.isNotEmpty() && it.all(selectedKeys::contains) })
    val clicks = remember(row.id) { TimelineTrackClicks() }
    val tags = buildList {
        add("timeline-row")
        add(row.kind.name.lowercase())
        if (isFocused) add("focused")
        if (row.selected || row.lane != null && controller.selectedLane === row.lane) add("scene-selected")
        if (row.pinned) add("pinned")
        if (row.locked) add("locked")
        if (!row.visible) add("muted")
    }
    Box(
        id = "header-${row.id}",
        tags = tags,
        modifier = Modifier.position(0.px, top.px).size(width.px, row.height.px).input(
            hoverable = true, clickable = true,
        ).onClick { event ->
            if (event.button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                onMenu(event)
                event.consume()
                return@onClick
            }
            if (!event.isLeftButton()) return@onClick
            val doubleClick = clicks.click(event.frame?.nowMillis ?: return@onClick)
            when {
                row.lane?.selectable == true -> controller.selectLane(row.lane)
                doubleClick || (!isCurveView && row.curve != null) -> {
                    if (row.curve != null || (readOnly || !row.locked) && row.visible) {
                        controller.selectTrackKeys(rowCurves, additive = event.isAdditiveSelection())
                    }
                }
                else -> {
                    if (isCurveView && rowCurves.isNotEmpty()) {
                        controller.focusCurves(rowCurves, additive = event.modifiers and GLFW.GLFW_MOD_CONTROL != 0)
                    }
                    if (row.group != null) row.group.isCollapsed = !row.group.isCollapsed
                    else if (!isCurveView && !event.isAdditiveSelection()) controller.clearSelection()
                }
            }
            event.consume()
            refresh()
        },
    ) {
        Row(
            modifier = Modifier.size(100.percent, 100.percent).alignItems(vertical = UiAlign.CENTER)
                .padding(0.px, 0.px, TrackRowEndPadding.px, 0.px).gap(2.px),
        ) {
            Box(modifier = Modifier.size((4f + row.depth * 10f).px, 1.px))
            when {
                row.group != null -> DisclosureArrow("${row.id}-fold", !row.group.isCollapsed) {
                    row.group.isCollapsed = !row.group.isCollapsed
                    refresh()
                }

                else -> Box(modifier = Modifier.size(10.px, 1.px))
            }
            row.color?.let { swatch ->
                Box(
                    modifier = Modifier.size(3.px, 10.px).align(vertical = UiAlign.CENTER)
                        .background(swatch.toUiColor(if (row.visible) 1f else 0.35f)).borderRadius(1.5f)
                        .margin(0.px, 0.px, 3.px, 0.px),
                )
            }
            Text(
                row.label,
                tags = listOf("timeline-row-label"),
                modifier = Modifier.size(0.px, UiLength.Fit).grow(1f).align(vertical = UiAlign.CENTER)
                    .textOverflow(UiTextOverflow.DOTS),
            )
            row.lane?.headerControls?.invoke()
            HeaderControls(row, controller, refresh, readOnly)
        }
    }
}

@Composable
private fun HeaderControls(row: TimelineRow, controller: TimelineController, refresh: () -> Unit, readOnly: Boolean) {
    val hideGroup = controller.onHideGroup
    val property = row.property.takeIf { row.kind == TimelineRowKind.PROPERTY || row.kind == TimelineRowKind.CHANNEL }
    val group = row.group

    PinToggle("${row.id}-pin", row.pinned) {
        toggleRowPin(row)
        refresh()
    }

    if (!readOnly && (property != null && controller.onHideProperty != null || group != null && hideGroup != null)) {
        RowToggle(
            "${row.id}-remove",
            TimelineIcons.CLOSE,
            TimelineLang.TRACK_REMOVE.lang,
            tags = listOf("hide-track")
        ) {
            if (property != null) {
                controller.unlist(property, row.curve.takeIf { row.kind == TimelineRowKind.CHANNEL })
            } else {
                group?.let { hideGroup?.invoke(it) }
            }
            refresh()
        }
    }

    when (row.kind) {
        TimelineRowKind.CHANNEL -> {
            val curve = row.curve ?: return
            val owner = row.property ?: return
            VisibilityToggle("${row.id}-visible", curve.isVisible) {
                curve.isVisible = !curve.isVisible
                if (!readOnly) controller.notifyKeysChanged()
                refresh()
            }
            // Locking stays a matter of the whole property: its channels are keyed together.
            if (!readOnly) {
                LockToggle("${row.id}-lock", owner.isLocked) {
                    owner.isLocked = !owner.isLocked
                    refresh()
                }
            }
        }

        TimelineRowKind.PROPERTY -> {
            val owner = row.property ?: return
            VisibilityToggle("${row.id}-visible", owner.isVisible) {
                owner.isVisible = !owner.isVisible
                owner.curves.forEach { it.isVisible = owner.isVisible }
                if (!readOnly) controller.notifyKeysChanged()
                refresh()
            }
            if (!readOnly) {
                LockToggle("${row.id}-lock", owner.isLocked) {
                    owner.isLocked = !owner.isLocked
                    refresh()
                }
            }
        }

        TimelineRowKind.GROUP -> {
            val owner = row.group ?: return
            VisibilityToggle("${row.id}-visible", owner.isVisible) {
                owner.isVisible = !owner.isVisible
                owner.allProperties().forEach { property ->
                    property.isVisible = owner.isVisible
                    property.curves.forEach { it.isVisible = owner.isVisible }
                }
                if (!readOnly) controller.notifyKeysChanged()
                refresh()
            }
            if (!readOnly) {
                LockToggle("${row.id}-lock", owner.isLocked) {
                    owner.isLocked = !owner.isLocked
                    refresh()
                }
            }
        }

        TimelineRowKind.SEGMENTS -> {
            if (readOnly) return
            val lane = row.lane ?: return
            val hide = controller.onHideLane ?: return
            RowToggle(
                "${row.id}-remove",
                TimelineIcons.CLOSE,
                TimelineLang.TRACK_REMOVE.lang,
                tags = listOf("hide-track")
            ) {
                hide(lane)
                refresh()
            }
        }
    }
}

@Composable
private fun VisibilityToggle(id: String, visible: Boolean, onClick: () -> Unit) = RowToggle(
    id,
    if (visible) TimelineIcons.EYE else TimelineIcons.EYE_OFF,
    (if (visible) TimelineLang.TRACK_HIDE else TimelineLang.TRACK_SHOW).lang,
    tags = if (visible) listOf("on") else emptyList(),
    onClick = onClick,
)

@Composable
private fun LockToggle(id: String, locked: Boolean, onClick: () -> Unit) = RowToggle(
    id,
    if (locked) TimelineIcons.LOCK else TimelineIcons.LOCK_OPEN,
    (if (locked) TimelineLang.TRACK_UNLOCK else TimelineLang.TRACK_LOCK).lang,
    active = locked,
    onClick = onClick,
)

@Composable
private fun PinToggle(id: String, pinned: Boolean, onClick: () -> Unit) = RowToggle(
    id,
    TimelineIcons.PIN,
    (if (pinned) TimelineLang.TRACK_UNPIN else TimelineLang.TRACK_PIN).lang,
    active = pinned,
    tags = if (pinned) listOf("on") else listOf("pin-track"),
    onClick = onClick,
)

private fun toggleRowPin(row: TimelineRow) {
    when (row.kind) {
        TimelineRowKind.GROUP -> row.group?.let { it.isPinned = !it.isPinned }
        TimelineRowKind.PROPERTY, TimelineRowKind.CHANNEL -> row.property?.let { it.isPinned = !it.isPinned }
        TimelineRowKind.SEGMENTS -> row.lane?.let { it.isPinned = !it.isPinned }
    }
}

@Composable
private fun RowToggle(
    id: String,
    icon: String,
    tooltip: String,
    active: Boolean = false,
    tags: List<String> = emptyList(),
    onClick: () -> Unit,
) = IconButton(
    icon,
    tooltip,
    id = id,
    active = active,
    tags = listOf("timeline-row-toggle") + tags,
    modifier = Modifier.align(vertical = UiAlign.CENTER),
    onClick = onClick,
)

@Composable
private fun DisclosureArrow(id: String, expanded: Boolean, onClick: () -> Unit) {
    Box(
        id = id,
        tags = listOf("tree-expander"),
        attributes = mapOf("expanded" to expanded.toString()),
        modifier = Modifier.size(10.px, 10.px).margin(0.px).align(vertical = UiAlign.CENTER).cursor(UiCursorShape.HAND)
            .onClick {
                onClick()
                it.consume()
            },
    )
}

/**
 * What a right click on a track offers: its keys, whether it shows and takes edits, the basis a
 * rotation is keyed in, and taking it off the list.
 */
private fun trackMenu(controller: TimelineController, row: TimelineRow, refresh: () -> Unit): List<UiDropdownItem> =
    buildList {
        row.lane?.takeIf { it.selectable }?.menu?.let { addAll(it(controller.currentTime, null)) }
        add(
            UiDropdownItem(
                (if (row.pinned) TimelineLang.TRACK_UNPIN else TimelineLang.TRACK_PIN).lang,
                mark = UiMenuParts.icon(TimelineIcons.PIN),
            ) {
                toggleRowPin(row)
                refresh()
            },
        )

        val keys = row.curves.flatMap { it.keyframes }
        if (row.kind != TimelineRowKind.SEGMENTS) {
            add(UiDropdownItem(TimelineLang.TRACK_SELECT_KEYS.lang, enabled = keys.isNotEmpty() && !row.locked) {
                controller.selectTrackKeys(row.curves)
                refresh()
            })
        }

        val property = row.property.takeIf { row.kind == TimelineRowKind.PROPERTY || row.kind == TimelineRowKind.CHANNEL }
        if (row.curve != null && controller.canPaste) {
            add(UiDropdownItem(TimelineLang.PASTE.lang, enabled = !row.locked && controller.canPasteTo(row.curve)) {
                controller.pasteKeyframes(controller.currentTime, row.curve)
                refresh()
            })
        }
        val type = property?.type as? RotationPropertyType
        if (property != null && type != null) {
            add(
                UiDropdownItem(
                    TimelineLang.ROTATION_MODE.lang,
                    separatorBefore = true,
                    children = RotationMode.entries.map { mode ->
                        UiDropdownItem(rotationModeLabel(mode), mark = UiMenuParts.radio(type.mode == mode)) {
                            controller.edit(TimelineEdits.ROTATION_BASIS) { property.setRotationMode(mode) }
                            refresh()
                        }
                    },
                )
            )
        }

        val hideGroup = controller.onHideGroup
        val group = row.group
        if (property != null && controller.onHideProperty != null) {
            add(UiDropdownItem(TimelineLang.TRACK_REMOVE.lang, mark = UiMenuParts.icon(TimelineIcons.CLOSE), separatorBefore = true) {
                controller.unlist(property, row.curve.takeIf { row.kind == TimelineRowKind.CHANNEL })
                refresh()
            })
        } else if (group != null && hideGroup != null) {
            add(UiDropdownItem(TimelineLang.TRACK_REMOVE.lang, mark = UiMenuParts.icon(TimelineIcons.CLOSE), separatorBefore = true) {
                hideGroup(group)
                refresh()
            })
        }
    }

@Composable
/** A text button in the timeline's look; [primary] marks the one a dialog confirms with. */
fun ToolbarButton(label: String, id: String, primary: Boolean = false, onClick: () -> Unit) = Button(
    label,
    id = id,
    kind = if (primary) UiButtonKind.PRIMARY else UiButtonKind.NORMAL,
    tags = listOf("timeline-text-button"),
    onClick = onClick,
)

@Composable
private fun TimelineSeparator() {
    Box(tags = listOf("timeline-separator"))
}

internal fun formatSeconds(value: Float): String = "%.2f".format(value).replace(',', '.')

/** Zoom keeping the visible center roughly fixed; used by the toolbar buttons. */
internal fun zoomAroundCenter(controller: TimelineController, factor: Float) {
    controller.pixelsPerSecond = (controller.pixelsPerSecond * factor).coerceIn(TimelineMinZoom, TimelineMaxZoom)
}

internal const val TimelineZoomButtonFactor = 1.25f

/** The overflow menu hangs under its button, flush with its right edge, since the button ends the bar. */
private val OverflowMenuAlignment = UiPopupAlignment(anchorHorizontal = UiAlign.END, popupHorizontal = UiAlign.END)
