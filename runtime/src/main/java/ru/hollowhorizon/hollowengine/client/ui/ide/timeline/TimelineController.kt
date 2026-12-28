@file:Suppress("UNCHECKED_CAST")

package ru.hollowhorizon.hollowengine.client.ui.ide.timeline

import ru.hollowhorizon.hollowengine.common.animation.DiscreteValue
import ru.hollowhorizon.hollowengine.client.ui.HollowUiContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ru.hollowhorizon.hollowengine.client.history.SnapshotStep
import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.history.UndoOwner
import ru.hollowhorizon.hollowengine.client.ui.ChangeSignal
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.common.animation.CurveInterpolation
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class PlaybackMode {
    LOOP, ONCE
}

/** Which editor the timeline lanes are showing. */
enum class TimelineViewMode {
    /** Keys as points on their lane. */
    DOPE_SHEET,

    /** Channel values as editable curves, shaping the motion itself. */
    CURVES,
}

class TimelineController(override val history: UndoHistory = UndoHistory()) : UndoOwner {
    companion object {
        const val KEYFRAME_TIME_EPSILON = ChannelCurve.KEY_TIME_EPSILON
        private const val DEFAULT_CURVE_SPAN = 20f
    }

    val groups = mutableStateListOf<TrackGroup>()

    /** Lanes of segments that stand on their own above the groups, such as a montage's clips. */
    val lanes = mutableStateListOf<SegmentLane>()

    internal var selectedLane by mutableStateOf<SegmentLane?>(null)
        private set

    internal fun selectLane(lane: SegmentLane) {
        clearSelection()
        selectedLane = lane
    }

    internal var laneEffects: HollowUiContent? = null
    internal var acceptsFile: ((String) -> Boolean)? = null
    internal var dropFile: ((SegmentLane?, String, Float) -> Unit)? = null
    var currentTime by mutableStateOf(0f)
    var isPlaying by mutableStateOf(false)
    var workAreaEnd by mutableStateOf(10f)
    val playbackMode = mutableStateOf(PlaybackMode.LOOP)
    val playbackSpeed = mutableStateOf(1f)

    var pixelsPerSecond by mutableStateOf(100f)

    /**
     * The earliest time the lanes reach, never after zero: the window moves it back as the view nears it, so the time
     * goes on to the left without end. Where everything stands across the lanes is measured from it.
     */
    var viewStart by mutableStateOf(0f)
    var viewMode by mutableStateOf(TimelineViewMode.DOPE_SHEET)
    var headerWidth by mutableStateOf(312f)
    var trackSearchQuery by mutableStateOf("")
    var onlyKeyed by mutableStateOf(false)
    var onlyAtPlayhead by mutableStateOf(false)
    val curveAxis = TimelineCurveAxis(DEFAULT_CURVE_SPAN)

    val curveValueCenter: Float get() = curveAxis.center
    val curveValueSpan: Float get() = curveAxis.span

    val selectedKeyframes = mutableStateListOf<Keyframe>()

    val focusedCurves = mutableStateListOf<ChannelCurve>()
    internal var graphOverview by mutableStateOf(false)
    internal var sceneSelectionRevision by mutableStateOf(0)
        private set

    internal fun sceneSelectionChanged() {
        sceneSelectionRevision++
        graphOverview = false
        focusedCurves.clear()
    }
    internal val targetTracks = mutableStateListOf<ChannelCurve>()
    var isWorkAreaSelected by mutableStateOf(false)
    var isCameraPreviewEnabled by mutableStateOf(false)

    /**
     * Auto-keying: while it is on, the owner writes what the author changes in the inspector or with
     * a gizmo as keys at the playhead through [recordKeys], instead of into the value the tracks start from.
     */
    var isRecording by mutableStateOf(false)

    internal class RecordedKeys(val propertyId: String, val channels: Set<Int>, val time: Float)
    internal var pendingRecording by mutableStateOf<RecordedKeys?>(null)
        private set

    internal fun consumeRecording(request: RecordedKeys): Boolean {
        if (pendingRecording !== request) return false
        pendingRecording = null
        return isRecording && (isPlaying || currentTime == request.time)
    }

    /** The tracks as they were when the transaction under way began. */
    private var transactionStart: TimelineSnapshot? = null
    private var transactionLabel = UndoLabel.EDIT


    var onChanged: (() -> Unit)? = null
    var onTimeChanged: (() -> Unit)? = null
    var onPreviewChanged: (() -> Unit)? = null
    var captureExtraState: (() -> Any?)? = null
    var restoreExtraState: ((Any?) -> Unit)? = null

    var onHideProperty: ((AnimProperty<*>) -> Unit)? = null
    var onHideGroup: ((TrackGroup) -> Unit)? = null
    var onHideLane: ((SegmentLane) -> Unit)? = null

    /**
     * Takes [curve] of [property] off the track list, or the whole property when [curve] is null or the last of its
     * channels listed; what lists a property is the editor's, through [onHideProperty].
     */
    fun unlist(property: AnimProperty<*>, curve: ChannelCurve?) {
        val hide = onHideProperty ?: return
        if (curve != null && property.curves.any { it !== curve && it.isListed }) {
            curve.isListed = false
            return
        }
        property.curves.forEach { it.isListed = true }
        hide(property)
    }

    /** Lists again every channel taken off the list alone, as showing every track does. */
    fun relistChannels() = allProperties().forEach { property -> property.curves.forEach { it.isListed = true } }

    /** True when any lane, group, or property is currently pinned to bypass filters. */
    val hasPinnedTracks: Boolean
        get() = lanes.any { it.isPinned } || groups.any { it.hasPinnedContent }

    /** Clears [SegmentLane.isPinned], [TrackGroup.isPinned], and [AnimProperty.isPinned] across the timeline. */
    fun unpinAll() {
        lanes.forEach { it.isPinned = false }
        fun clearGroup(group: TrackGroup) {
            group.isPinned = false
            group.lanes.forEach { it.isPinned = false }
            group.properties.forEach { it.isPinned = false }
            group.children.forEach(::clearGroup)
        }
        groups.forEach(::clearGroup)
    }

    /** What the menu by the track list does; without it there is no menu. */
    var listing: TrackListing? = null

    fun group(path: List<String>): TrackGroup {
        require(path.isNotEmpty()) { "Timeline group path must not be empty" }
        var currentGroups: MutableList<TrackGroup> = groups
        var group: TrackGroup? = null
        for (name in path) {
            group = currentGroups.find { it.nameState == name } ?: TrackGroup(name).also { currentGroups.add(it) }
            currentGroups = group.children
        }
        return group ?: error("Timeline group path is empty")
    }

    fun <T> addProperty(path: List<String>, property: AnimProperty<T>): AnimProperty<T> {
        group(path).properties.add(property)
        return property
    }

    fun allProperties(): List<AnimProperty<*>> = groups.flatMap { it.allProperties() }

    fun allCurves(): List<ChannelCurve> = allProperties().flatMap { it.curves }

    fun propertyOf(curve: ChannelCurve): AnimProperty<*>? =
        allProperties().firstOrNull { property -> property.curves.any { it === curve } }

    fun propertyOf(keyframe: Keyframe): AnimProperty<*>? =
        allProperties().firstOrNull { it.curveOf(keyframe) != null }

    fun curveOf(keyframe: Keyframe): ChannelCurve? = allCurves().firstOrNull { curve ->
        curve.keyframes.any { it === keyframe }
    }

    fun isLocked(property: AnimProperty<*>): Boolean {
        if (property.isLocked) return true
        return groupOf(property)?.let { isLocked(it) } == true
    }

    fun groupOf(property: AnimProperty<*>): TrackGroup? {
        fun findIn(candidates: List<TrackGroup>): TrackGroup? {
            candidates.forEach { group ->
                if (property in group.properties) return group
                findIn(group.children)?.let { return it }
            }
            return null
        }
        return findIn(groups)
    }

    private fun isLocked(group: TrackGroup): Boolean {
        if (group.isLocked) return true
        return parentOf(group)?.let { isLocked(it) } == true
    }

    private fun parentOf(group: TrackGroup): TrackGroup? {
        fun findIn(candidates: List<TrackGroup>): TrackGroup? {
            candidates.forEach { candidate ->
                if (group in candidate.children) return candidate
                findIn(candidate.children)?.let { return it }
            }
            return null
        }
        return findIn(groups)
    }

    internal var seekGeneration = 0
        private set
    private var playedBeforeLoop by mutableStateOf(0f)
    internal val elapsedTime get() = playedBeforeLoop + currentTime
    internal var loopCount = 0
        private set

    fun onUpdate(deltaSeconds: Float) {
        if (isPlaying) {
            val end = workAreaEnd
            val next = currentTime + deltaSeconds * playbackSpeed.value
            when {
                next < end -> setPlayhead(next)
                end > 0f && playbackMode.value == PlaybackMode.LOOP -> {
                    val loops = (next / end).toInt()
                    playedBeforeLoop += loops * end
                    loopCount += loops
                    setPlayhead(next % end)
                }
                else -> {
                    isPlaying = false
                    playedBeforeLoop = 0f
                    setPlayhead(0f)
                }
            }
        }
        allProperties().forEach { it.update(currentTime) }
    }

    internal fun resizeWorkArea(end: Float) {
        if (end == workAreaEnd) return
        workAreaEnd = end
        if (currentTime > end) applyCurrentTime(0f)
        notifyKeysChanged()
    }

    fun applyCurrentTime(time: Float) {
        if (time != currentTime || playedBeforeLoop != 0f) seekGeneration++
        playedBeforeLoop = 0f
        setPlayhead(time)
    }

    private fun setPlayhead(time: Float) {
        currentTime = time.coerceIn(0f, workAreaEnd)
        onTimeChanged?.invoke()
    }

    /**
     * Moves the playhead to where whatever is being edited has actually got to.
     */
    fun followPlayhead(time: Float) {
        val end = workAreaEnd
        currentTime = if (end > 0f) time.mod(end) else time.coerceAtLeast(0f)
        playedBeforeLoop = (time - currentTime).coerceAtLeast(0f)
        allProperties().forEach { it.update(currentTime) }
    }

    fun applyCameraPreviewEnabled(isEnabled: Boolean) {
        isCameraPreviewEnabled = isEnabled
        onPreviewChanged?.invoke()
    }

    fun togglePlayback() {
        isPlaying = !isPlaying
    }

    /**
     * Bumped to ask the window to fit the work area into the lanes; only the window knows how wide
     * they are.
     */
    var frameTimeRequests by mutableStateOf(0)
        private set

    fun requestFrameTime() {
        frameTimeRequests++
    }

    /** Bumped to ask the window to scroll the playhead into the middle of the lanes, keeping the zoom. */
    var centerPlayheadRequests by mutableStateOf(0)
        private set

    fun requestCenterPlayhead() {
        centerPlayheadRequests++
    }

    /**
     * Moves the playhead to the nearest key or segment edge after it ([direction] > 0) or before it, on the tracks the
     * list shows. Returns false when there is none that way.
     */
    fun jumpToKey(direction: Int): Boolean {
        val now = currentTime
        val times = TimelineTracks(this).times()
        val target = if (direction > 0) {
            times.filter { it > now + KEYFRAME_TIME_EPSILON }.minOrNull()
        } else {
            times.filter { it < now - KEYFRAME_TIME_EPSILON }.maxOrNull()
        } ?: return false
        isPlaying = false
        applyCurrentTime(target)
        return true
    }

    fun isSelected(keyframe: Keyframe): Boolean = selectedKeyframes.any { it === keyframe }

    private val keyChanges = ChangeSignal()

    /** Observed by timeline canvases and reactive readers whenever any keyframe mutates. */
    val keysRevision: Int get() = keyChanges.version

    fun observeKeys(): Int = keyChanges.observe()

    /** Tells whoever draws or keeps the keys that they changed. */
    fun notifyKeysChanged() {
        keyChanges.markChanged()
        onChanged?.invoke()
    }

    /** Handles picked in the graph on their own, which G, R and S turn and stretch about their keys. */
    val selectedHandles = mutableStateListOf<HandlePick>()

    fun isSelected(keyframe: Keyframe, side: TangentSide): Boolean =
        selectedHandles.any { it.keyframe === keyframe && it.side == side }

    /** Whether the graph shows the handles of [keyframe]: it is picked, or one of its handles is. */
    fun showsHandles(keyframe: Keyframe): Boolean = isSelected(keyframe) || selectedHandles.any { it.keyframe === keyframe }

    /** Adds [picks] to the handles picked alone. */
    fun selectHandles(picks: List<HandlePick>) {
        picks.forEach { pick -> if (!isSelected(pick.keyframe, pick.side)) selectedHandles += pick }
    }

    /** Picks the [side] handle of [keyframe] alone, or adds it to what is picked, or takes it off. */
    fun selectHandle(keyframe: Keyframe, side: TangentSide, additive: Boolean) {
        targetTracks.clear()
        if (additive) {
            if (isSelected(keyframe, side)) selectedHandles.removeAll { it.keyframe === keyframe && it.side == side }
            else selectedHandles += HandlePick(keyframe, side)
            return
        }
        selectSegment(null, null)
        selectedKeyframes.clear()
        selectedHandles.clear()
        selectedHandles += HandlePick(keyframe, side)
        isWorkAreaSelected = false
    }

    fun clearSelection() {
        targetTracks.clear()
        clearSelectedItems()
    }

    internal fun clearSelectedItems() {
        selectedKeyframes.clear()
        selectedHandles.clear()
        isWorkAreaSelected = false
        selectSegment(null, null)
    }

    /** One segment picked together with the lane that owns it. */
    data class SegmentPick(val lane: SegmentLane, val segment: TimelineSegment)

    /** Segments currently picked across any [SegmentLane]; picking segments clears keyframes and vice versa. */
    val selectedSegments = mutableStateListOf<SegmentPick>()

    /** The primary segment picked on a [SegmentLane], or null when none is selected. */
    val selectedSegment: TimelineSegment?
        get() = selectedSegments.lastOrNull()?.segment

    /** Optional owner hooks for segment copy/cut/paste/duplicate/delete and multi-segment batch commits. */
    internal var keyMenuItems: (() -> List<UiDropdownItem>)? = null
    var segmentActions: SegmentActions? = null

    fun isSegmentSelected(segment: TimelineSegment): Boolean = selectedSegments.any { it.segment === segment }

    fun allShownLanes(): List<SegmentLane> = TimelineTracks(this, graph = false).lanes.toList()

    /**
     * Picks [segment] on [lane], or nothing. Without [notify] the lanes are not told, as when the owner rebuilt
     * its segments and only puts back the one that was picked.
     */
    fun selectSegment(lane: SegmentLane?, segment: TimelineSegment?, notify: Boolean = true) {
        val picks = if (lane != null && segment != null) listOf(SegmentPick(lane, segment)) else emptyList()
        selectSegments(picks, additive = false, notify = notify)
    }

    fun selectSegments(picks: List<SegmentPick>, additive: Boolean, notify: Boolean = true) {
        selectedLane = null
        val previousLanes = selectedSegments.mapTo(LinkedHashSet()) { it.lane }
        val prevPrimary = selectedSegments.lastOrNull()
        if (!additive) {
            selectedSegments.clear()
        }
        if (picks.isNotEmpty()) {
            targetTracks.clear()
            selectedKeyframes.clear()
            selectedHandles.clear()
            isWorkAreaSelected = false
        }
        picks.forEach { pick ->
            if (!isSegmentSelected(pick.segment)) selectedSegments += pick
        }
        if (!notify) return
        val nextPrimary = selectedSegments.lastOrNull()
        val activeLanes = selectedSegments.mapTo(LinkedHashSet()) { it.lane }
        previousLanes.forEach { oldLane ->
            if (oldLane !in activeLanes) oldLane.onSelect?.invoke(null)
        }
        if (nextPrimary != null && nextPrimary.segment !== prevPrimary?.segment) {
            nextPrimary.lane.onSelect?.invoke(nextPrimary.segment)
        } else if (nextPrimary == null && prevPrimary != null) {
            prevPrimary.lane.onSelect?.invoke(null)
        }
    }

    fun toggleSegmentSelection(lane: SegmentLane, segment: TimelineSegment) {
        val existingIdx = selectedSegments.indexOfFirst { it.segment === segment }
        if (existingIdx >= 0) {
            val remaining = selectedSegments.toMutableList().apply { removeAt(existingIdx) }
            selectSegments(remaining, additive = false, notify = true)
        } else {
            selectSegments(listOf(SegmentPick(lane, segment)), additive = true, notify = true)
        }
    }

    fun selectAllSegments(): Boolean {
        val all = allShownLanes().flatMap { lane -> lane.segments.map { SegmentPick(lane, it) } }
        if (all.isEmpty()) return false
        selectSegments(all, additive = false, notify = true)
        return true
    }

    fun commitSegmentBatch(picks: List<SegmentPick>) {
        if (picks.isEmpty()) return
        if (segmentActions?.commitBatch(picks) == true) return
        picks.forEach { pick -> pick.lane.onEdit?.invoke(pick.segment) }
    }

    fun nudgeSelectedSegments(deltaSeconds: Float): Boolean {
        val picks = selectedSegments.toList()
        if (picks.isEmpty()) return false
        val minStart = picks.minOf { it.segment.start }
        val clamped = if (minStart + deltaSeconds < 0f) -minStart else deltaSeconds
        if (abs(clamped) <= 1e-6f) return true
        picks.forEach { pick ->
            pick.segment.start = (pick.segment.start + clamped).coerceAtLeast(0f)
        }
        commitSegmentBatch(picks)
        return true
    }

    fun select(keys: List<Keyframe>, additive: Boolean) {
        targetTracks.clear()
        if (keys.isNotEmpty()) selectSegment(null, null)
        if (!additive) {
            selectedKeyframes.clear()
            selectedHandles.clear()
        }
        val picked = selectedKeyframes.toMutableSet()
        selectedKeyframes.addAll(keys.filter(picked::add))
        isWorkAreaSelected = false
    }

    fun isFocused(curve: ChannelCurve): Boolean = focusedCurves.any { it === curve }

    fun focusCurves(curves: List<ChannelCurve>, additive: Boolean) {
        val editable = curves.filter { it.spec.supportsCurveEditor }
        if (editable.isEmpty()) return
        if (additive) {
            val allFocused = editable.all { isFocused(it) }
            if (allFocused) editable.forEach { curve -> focusedCurves.removeAll { it === curve } }
            else editable.forEach { curve -> if (!isFocused(curve)) focusedCurves.add(curve) }
        } else {
            val alreadyExactly = focusedCurves.size == editable.size && editable.all { isFocused(it) }
            focusedCurves.clear()
            if (!alreadyExactly) focusedCurves.addAll(editable)
        }
        targetTracks.clear()
        targetTracks.addAll(focusedCurves)
        graphOverview = focusedCurves.isEmpty()
        if (viewMode == TimelineViewMode.CURVES) frameCurves()
    }

    fun selectStacked(pressed: Keyframe, stacked: List<Keyframe>, additive: Boolean) {
        if (additive) {
            toggleSelection(listOf(pressed))
            return
        }
        val stack = if (stacked.any { it === pressed }) stacked else stacked + pressed
        if (stack.size > 1 && selectedKeyframes.size == 1) {
            val current = stack.indexOfFirst { isSelected(it) }
            if (current >= 0) {
                select(listOf(stack[(current + 1) % stack.size]), additive = false)
                return
            }
        }
        if (!isSelected(pressed)) select(listOf(pressed), additive = false)
    }

    fun toggleSelection(keys: List<Keyframe>) {
        targetTracks.clear()
        val allSelected = keys.all { isSelected(it) }
        if (allSelected) keys.forEach { key -> selectedKeyframes.removeAll { it === key } }
        else keys.forEach { key -> if (!isSelected(key)) selectedKeyframes.add(key) }
        isWorkAreaSelected = false
    }

    /** Changes the tracks with [block], as one step called [label]; inside a transaction it joins that one. */
    fun edit(label: UndoLabel, block: () -> Unit) {
        val before = createSnapshot().takeIf { transactionStart == null }
        block()
        notifyKeysChanged()
        if (before != null) recordSince(before, label)
    }

    fun deleteSelectedKeyframes() {
        edit(TimelineEdits.DELETE_KEYS) {
            val doomed = selectedKeyframes.toList()
            allProperties().forEach { property ->
                if (isLocked(property)) return@forEach
                property.curves.forEach { curve ->
                    curve.keyframes.removeAll { key -> doomed.any { it === key } }
                }
            }
            selectedKeyframes.clear()
        }
    }

    fun setKey(curve: ChannelCurve, time: Float, value: Float, selectKey: Boolean = true): Keyframe {
        val bounded = curve.spec.normalize(boundsOf(curve).clamp(value))
        val existing = curve.keyAt(time)
        val key = if (existing != null) {
            existing.value = bounded
            existing
        } else {
            val previous = curve.keyframes.filter { it.time <= time }.maxByOrNull { it.time }
            Keyframe(
                time = time,
                value = bounded,
                interpolation = if (curve.spec.supportsCurveEditor) {
                    previous?.interpolation ?: CurveInterpolation.BEZIER
                } else {
                    CurveInterpolation.CONSTANT
                },
            ).also { curve.keyframes.add(it) }
        }
        curve.sort()
        if (selectKey) select(listOf(key), additive = false)
        return key
    }

    internal fun cycleKeyValue(curve: ChannelCurve, key: Keyframe) {
        val options = curve.spec.valueOptions
        if (options.size < 2 || isLocked(propertyOf(curve) ?: return)) return
        val index = options.indexOfFirst { it.value == key.value }
        select(listOf(key), additive = false)
        setSelectedKeyframeValue(key, options[(index + 1) % options.size].value)
    }

    internal fun setSelectedKeyframeValue(reference: Keyframe, value: DiscreteValue) {
        val property = propertyOf(reference) ?: return
        if (isLocked(property) || reference.discrete?.accepts(value) != true) return
        edit(TimelineEdits.EDIT_VALUE) {
            for (key in selectedKeyframes) if (property.curveOf(key) != null) key.discrete = value
        }
    }

    fun setSelectedKeyframeValue(reference: Keyframe, value: Float) {
        val referenceCurve = curveOf(reference) ?: return
        val delta = value - reference.value
        edit(TimelineEdits.EDIT_VALUE) {
            selectedKeyframes.forEach { key ->
                if (key.discrete != null) return@forEach
                val property = propertyOf(key) ?: return@forEach
                if (isLocked(property)) return@forEach
                val curve = property.curveOf(key) ?: return@forEach
                val candidate = if (referenceCurve.spec.sampling == ChannelSampling.DISCRETE) {
                    if (curve.spec.valueOptions != referenceCurve.spec.valueOptions) return@forEach
                    value
                } else {
                    key.value + delta
                }
                key.value = curve.spec.normalize(boundsOf(curve).clamp(candidate))
            }
        }
    }

    /**
     * Keys every channel of [property] at [time]: with [values] when given, as what the edited thing shows there,
     * otherwise with what the curves already hold.
     */
    fun addKeyframes(property: AnimProperty<*>, time: Float, values: FloatArray? = null, discrete: DiscreteValue? = null): List<Keyframe> {
        if (isLocked(property)) return emptyList()
        return edited(TimelineEdits.ADD_KEY) {
            insertKeys(property, time, values, discrete).also { select(it, additive = false) }
        }
    }

    /** Inserts one property's channels inside a caller-owned edit, without changing the selection. */
    internal fun insertKeys(property: AnimProperty<*>, time: Float, values: FloatArray?, discrete: DiscreteValue? = null): List<Keyframe> =
        property.curves.mapIndexed { channel, curve ->
            if (property.type is DiscretePropertyType) {
                val step = discrete ?: property.valueAt(time) as DiscreteValue
                val existing = curve.keyAt(time)
                if (existing != null) {
                    existing.discrete = step
                    return@mapIndexed existing
                }
                return@mapIndexed Keyframe(time, step).also {
                    curve.keyframes.add(it)
                    curve.sort()
                }
            }
            val current = curve.valueAt(time, defaultChannel(property, channel))
            val value = values?.getOrNull(channel)?.let { curve.spec.unwrap(it, current) } ?: current
            setKey(curve, time, value, selectKey = false)
        }

    /**
     * Keys [values] (channel to value) of [property] at the playhead, the way auto-keying records an
     * edit. A channel keyed for the first time away from the start also gets a key at zero holding
     * [previous], what it was before the edit, so the edit animates from there rather than jumping.
     */
    fun recordKeys(
        property: AnimProperty<*>,
        values: Map<Int, Float>,
        previous: FloatArray? = null,
    ) {
        if (values.isEmpty() || isLocked(property)) return
        val time = currentTime
        edit(TimelineEdits.RECORD_KEYS) {
            values.forEach { (channel, value) ->
                val curve = property.curves.getOrNull(channel) ?: return@forEach
                val before = previous?.getOrNull(channel) ?: curve.valueAt(time, defaultChannel(property, channel))
                if (curve.keyframes.isEmpty() && time > KEYFRAME_TIME_EPSILON) {
                    setKey(curve, 0f, before, selectKey = false)
                }
                setKey(curve, time, curve.spec.unwrap(value, curve.valueAt(time, before)), selectKey = false)
            }
        }
        revealRecording(property, values.keys, time)
    }

    internal fun recordDiscrete(property: AnimProperty<*>, value: DiscreteValue) {
        if (isLocked(property)) return
        val time = currentTime
        edit(TimelineEdits.RECORD_KEYS) { insertKeys(property, time, null, value) }
        revealRecording(property, setOf(0), time)
    }

    private fun revealRecording(property: AnimProperty<*>, channels: Set<Int>, time: Float) {
        if (isRecording) {
            generateSequence(groupOf(property), ::parentOf).forEach { it.isCollapsed = false }
            pendingRecording = RecordedKeys(property.id, channels.toSet(), time)
        }
    }

    private fun defaultChannel(property: AnimProperty<*>, channel: Int): Float {
        val values = FloatArray(property.channels.size)
        property.decomposeDefault(values)
        return values.getOrElse(channel) { 0f }
    }

    internal val clipboardOwner = Any()
    internal var keyClipboard = TimelineClipboard()
    internal var canEditKeys: () -> Boolean = { true }
    internal var resolvePasteTracks: (Set<String>) -> Map<String, PasteTrack> = { emptyMap() }

    val canPaste: Boolean get() = keyClipboard.keys != null

    internal fun canPasteTo(curve: ChannelCurve?) = keyClipboard.keys?.canPaste(this, curve) == true

    fun clearKeyframeClipboard() {
        keyClipboard.keys = null
    }

    fun copySelectedKeyframes() {
        copyKeys()
    }

    private fun copyKeys(): Boolean {
        keyClipboard.keys = KeyframeClipboard.copy(this) ?: return false
        targetTracks.clear()
        segmentActions?.clearClipboard()
        return true
    }

    fun cutSelectedKeyframes() {
        if (canEditKeys() && copyKeys()) deleteSelectedKeyframes()
    }

    fun pasteKeyframes(time: Float = currentTime) = pasteKeyframes(time, null)

    internal fun pasteKeyframes(time: Float, destination: ChannelCurve?) {
        keyClipboard.keys?.paste(this, time, destination)
    }

    internal fun boundsOf(curve: ChannelCurve?): ChannelBounds {
        curve ?: return ChannelBounds.Unbounded
        val property = propertyOf(curve) ?: return ChannelBounds.Unbounded
        val channel = property.curves.indexOfFirst { it === curve }.takeIf { it >= 0 }
            ?: return ChannelBounds.Unbounded
        return property.bounds(channel)
    }

    internal var placement by mutableStateOf<KeyPlacement?>(null)
        private set

    fun duplicateSelectedKeyframes() {
        if (placement != null || dragDriver != null) return
        placement = KeyPlacement.start(this, null, viewMode == TimelineViewMode.CURVES)
    }

    internal fun finishPlacement(confirm: Boolean) {
        val pending = placement ?: return
        placement = null
        if (!pending.followsPointer) clearDrag()
        if (confirm) pending.commit()
    }

    var dragStartTimes: Map<Keyframe, Float>? = null
        private set
    var dragFocusKeyframe: Keyframe? = null
        private set

    var dragDriver: Keyframe? = null
        private set

    private var dragStartValues: Map<Keyframe, Float>? = null

    fun isDragDriver(keyframe: Keyframe): Boolean = dragDriver === keyframe

    fun beginKeyframeDrag(focus: Keyframe) {
        beginHistoryTransaction(TimelineEdits.MOVE_KEYS)
        dragStartTimes = selectedKeyframes.associateWith { it.time }
        dragFocusKeyframe = focus
        dragDriver = focus
    }

    fun beginCloneDrag(driver: Keyframe, withValues: Boolean): Boolean {
        val pending = KeyPlacement.start(this, driver, withValues) ?: return false
        placement = pending
        dragDriver = driver
        dragFocusKeyframe = pending.focus
        dragStartTimes = pending.items.associate { it.copy to it.original.time }
        return true
    }

    fun beginCurveDrag(focus: Keyframe) {
        beginKeyframeDrag(focus)
        dragStartValues = selectedKeyframes.associateWith { it.value }
    }

    fun applyKeyframeDrag(deltaSeconds: Float) {
        placement?.let { return it.move(deltaSeconds) }
        val starts = dragStartTimes ?: return
        if (moveKeyframesFromStarts(starts, deltaSeconds)) notifyKeysChanged()
    }

    fun applyCurveDrag(deltaSeconds: Float, deltaValue: Float) {
        placement?.let { return it.move(deltaSeconds, deltaValue) }
        val starts = dragStartTimes ?: return
        var changed = moveKeyframesFromStarts(starts, deltaSeconds)
        dragStartValues?.forEach { (keyframe, startValue) ->
            val target = boundsOf(curveOf(keyframe)).clamp(startValue + deltaValue)
            if (keyframe.value != target) {
                keyframe.value = target
                changed = true
            }
        }
        if (changed) notifyKeysChanged()
    }

    fun endKeyframeDrag() {
        if (placement != null) return finishPlacement(true)
        if (dragDriver == null) return
        clearDrag()
        commitHistoryTransaction()
    }

    private fun clearDrag() {
        dragStartTimes = null
        dragFocusKeyframe = null
        dragDriver = null
        dragStartValues = null
    }

    fun nudgeSelectedKeyframes(deltaSeconds: Float) {
        if (selectedKeyframes.isEmpty()) return
        edit(TimelineEdits.NUDGE_KEYS) {
            val starts = selectedKeyframes.associateWith { it.time }
            moveKeyframesFromStarts(starts, deltaSeconds)
        }
    }

    private fun moveKeyframesFromStarts(starts: Map<Keyframe, Float>, deltaSeconds: Float): Boolean {
        if (starts.isEmpty()) return false
        val dragged = starts.keys
        val targets = starts.mapValues { (_, startTime) -> startTime + deltaSeconds }
        val blocked = targets.any { (keyframe, target) ->
            curveOf(keyframe)?.keyframes?.any { other ->
                dragged.none { it === other } && abs(other.time - target) <= KEYFRAME_TIME_EPSILON
            } == true
        }
        if (blocked) return false

        var changed = false
        targets.forEach { (keyframe, target) ->
            if (keyframe.time != target) {
                keyframe.time = target
                changed = true
            }
        }
        if (changed) allCurves().forEach { it.sort() }
        return changed
    }

    fun applyPreset(preset: CurvePreset) {
        if (!canEditSelectedCurves) return
        edit(TimelineEdits.CURVE_PRESET) {
            selectedKeyframes.toList().forEach { key ->
                val curve = curveOf(key) ?: return@forEach
                if (!curve.spec.supportsCurveEditor) return@forEach
                val index = curve.keyframes.indexOfFirst { it === key }
                CurvePresets.apply(preset, key, curve.keyframes.getOrNull(index + 1))
            }
        }
    }

    fun setSelectedHandleMode(mode: HandleMode) {
        edit(TimelineEdits.EDIT_HANDLES) {
            selectedKeyframes.forEach { key ->
                val curve = curveOf(key) ?: return@forEach
                if (!curve.spec.supportsCurveEditor) return@forEach
                if (mode != HandleMode.AUTO) freezeAutoTangents(key)
                key.handleMode = mode
            }
        }
    }

    fun setTangent(
        keyframe: Keyframe,
        side: TangentSide,
        tangent: KeyTangent,
        mode: HandleMode,
        timeScale: Float,
        valueScale: Float,
    ) {
        val curve = curveOf(keyframe) ?: return
        if (!curve.spec.supportsCurveEditor) return
        if (keyframe.handleMode == HandleMode.AUTO) freezeAutoTangents(keyframe)
        keyframe.handleMode = mode
        curve.useSpline(keyframe, side)

        val clamped = when (side) {
            TangentSide.OUTGOING -> KeyTangent(tangent.time.coerceAtLeast(0f), tangent.value)
            TangentSide.INCOMING -> KeyTangent(tangent.time.coerceAtMost(0f), tangent.value)
        }
        keyframe.setTangent(side, clamped)

        if (mode == HandleMode.FREE) {
            notifyKeysChanged()
            return
        }
        val partnerSide = if (side == TangentSide.OUTGOING) TangentSide.INCOMING else TangentSide.OUTGOING
        val partner = TimelineCurve.mirror(
            dragged = clamped,
            partner = keyframe.tangent(partnerSide),
            timeScale = timeScale,
            valueScale = valueScale,
            mirrorLength = mode == HandleMode.MIRRORED,
        )
        if (partner != null) {
            keyframe.setTangent(partnerSide, partner)
            curve.useSpline(keyframe, partnerSide)
        }
        notifyKeysChanged()
    }

    fun smoothSelectedKeyframes() {
        if (!canEditSelectedCurves) return
        edit(TimelineEdits.SMOOTH_KEYS) {
            selectedKeyframes.forEach { key ->
                val curve = curveOf(key) ?: return@forEach
                if (!curve.spec.supportsCurveEditor) return@forEach
                key.interpolation = CurveInterpolation.BEZIER
                key.handleMode = HandleMode.AUTO
                key.incoming = KeyTangent.ZERO
                key.outgoing = KeyTangent.ZERO
            }
        }
    }

    private fun freezeAutoTangents(keyframe: Keyframe) {
        if (keyframe.handleMode != HandleMode.AUTO) return
        val curve = curveOf(keyframe) ?: return
        val tangents = curve.effectiveTangents(keyframe)
        keyframe.incoming = tangents.incoming
        keyframe.outgoing = tangents.outgoing
    }

    fun enterCurveView() {
        val wasDopeSheet = viewMode == TimelineViewMode.DOPE_SHEET
        focusedCurves.removeAll { !it.spec.supportsCurveEditor }
        viewMode = TimelineViewMode.CURVES
        if (wasDopeSheet) focusGraphSelection()
    }

    fun frameCurves() = fitGraph(DEFAULT_CURVE_SPAN)

    val canEditSelectedCurves: Boolean
        get() = selectedKeyframes.any { key -> curveOf(key)?.spec?.supportsCurveEditor == true }

    /** Starts a drag or a recording whose changes go back as one step called [label]. */
    fun beginHistoryTransaction(label: UndoLabel) {
        if (transactionStart != null) return
        transactionStart = createSnapshot()
        transactionLabel = label
    }

    fun commitHistoryTransaction() {
        val before = transactionStart ?: return
        transactionStart = null
        recordSince(before, transactionLabel)
    }

    fun clearHistory() {
        transactionStart = null
        history.clear()
    }

    private fun recordSince(before: TimelineSnapshot, label: UndoLabel) {
        if (createSnapshot() != before) history.record(SnapshotStep(this, label, before, ::createSnapshot, ::restoreFromHistory))
    }

    private fun restoreFromHistory(snapshot: TimelineSnapshot) {
        pendingRecording = null
        restoreSnapshot(snapshot)
        notifyKeysChanged()
        onTimeChanged?.invoke()
    }

    internal fun createSnapshot(): TimelineSnapshot = TimelineSnapshot(
        properties = allProperties().map { property ->
            PropertySnapshot(
                property = property,
                type = property.type,
                state = PropertyState.of(property),
                curves = property.curves,
                expressions = property.curves.map { it.expression },
                keys = property.curves.map { curve -> curve.keyframes.map { KeyframeState.of(it) } },
            )
        },
        currentTime = currentTime,
        workAreaEnd = workAreaEnd,
        extra = captureExtraState?.invoke(),
    )

    internal fun restoreSnapshot(snapshot: TimelineSnapshot) {
        val current = allProperties().toHashSet()
        val byId = current.groupBy { it.id }
        snapshot.properties.forEach { propertySnapshot ->
            val saved = propertySnapshot.property
            val property = if (saved in current) saved else byId[saved.id]?.singleOrNull() ?: return@forEach
            val curves = if (property !== propertySnapshot.property && property.channels == propertySnapshot.type.channels) {
                property.curves
            } else propertySnapshot.curves
            propertySnapshot.state.applyTo(property)
            curves.forEachIndexed { index, curve ->
                curve.expression = propertySnapshot.expressions[index]
                val keys = propertySnapshot.keys.getOrNull(index).orEmpty()
                if (curve.keyframes.size == keys.size) {
                    curve.keyframes.forEachIndexed { key, keyframe -> keys[key].applyTo(keyframe) }
                } else {
                    curve.keyframes.clear()
                    curve.keyframes.addAll(keys.map { it.toKeyframe() })
                }
            }
            val type = if (property.type is DiscretePropertyType) property.type else propertySnapshot.type
            property.restoreState(type, curves)
        }
        val liveKeys = allCurves().flatMap { it.keyframes }
        selectedKeyframes.retainAll { key -> liveKeys.any { it === key } }
        selectedHandles.retainAll { pick -> liveKeys.any { it === pick.keyframe } }
        keyChanges.markChanged()
        val liveCurves = allCurves()
        focusedCurves.retainAll { curve -> liveCurves.any { it === curve } }
        if (snapshot.currentTime != currentTime) playedBeforeLoop = 0f
        currentTime = snapshot.currentTime
        workAreaEnd = snapshot.workAreaEnd
        restoreExtraState?.invoke(snapshot.extra)
    }

    private fun <T> edited(label: UndoLabel, block: () -> T): T {
        var result: T? = null
        edit(label) { result = block() }
        return result as T
    }

}


/** Writes the channels of the property's default value into [into]. */
fun AnimProperty<*>.decomposeDefault(into: FloatArray) {
    (numericType as PropertyType<Any?>).decompose(defaultValue, into)
}

internal fun AnimProperty<*>.decomposeAt(time: Float): FloatArray {
    val values = FloatArray(channels.size)
    (numericType as PropertyType<Any?>).decompose(valueAt(time), values)
    return values
}

class TimelineCurveAxis(defaultSpan: Float) {
    var center by mutableStateOf(0f)
        private set
    var span by mutableStateOf(defaultSpan)
        private set

    var targetCenter by mutableStateOf(0f)
        private set
    var targetSpan by mutableStateOf(defaultSpan)
        private set

    private var centerVelocity = 0f
    private var spanVelocity = 0f
    private var lastFrame = 0L

    fun glideTo(center: Float, span: Float) {
        targetCenter = center
        targetSpan = span
    }

    fun snapTo(center: Float, span: Float) {
        glideTo(center, span)
        this.center = center
        this.span = span
        centerVelocity = 0f
        spanVelocity = 0f
    }

    fun advance(frameNanos: Long): Boolean {
        val previous = lastFrame
        lastFrame = frameNanos
        if (previous == 0L) return false

        val centerError = targetCenter - center
        val spanError = targetSpan - span
        val settled =
            abs(centerError) < span * 0.0005f && abs(centerVelocity) < span * 0.0005f && abs(spanError) < span * 0.0005f && abs(
                spanVelocity
            ) < span * 0.0005f
        if (settled) {
            if (center != targetCenter || span != targetSpan) {
                center = targetCenter
                span = targetSpan
                centerVelocity = 0f
                spanVelocity = 0f
                return true
            }
            return false
        }

        val dt = ((frameNanos - previous) / 1_000_000_000f).coerceIn(0f, 0.05f)
        centerVelocity += (centerError * SPRING_STIFFNESS - centerVelocity * SPRING_DAMPING) * dt
        spanVelocity += (spanError * SPRING_STIFFNESS - spanVelocity * SPRING_DAMPING) * dt
        center += centerVelocity * dt
        span = (span + spanVelocity * dt).coerceAtLeast(1e-4f)
        return true
    }

    private companion object {
        const val SPRING_STIFFNESS = 260f
        const val SPRING_DAMPING = 30f
    }
}
