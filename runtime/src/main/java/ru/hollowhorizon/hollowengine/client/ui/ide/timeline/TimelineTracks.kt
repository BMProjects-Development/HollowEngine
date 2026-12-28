package ru.hollowhorizon.hollowengine.client.ui.ide.timeline

private val TrackWords = Regex("\\s+")

/** One filter for the track list and commands that also reach inside collapsed groups. */
internal class TimelineTracks(
    controller: TimelineController,
    private val graph: Boolean = controller.viewMode == TimelineViewMode.CURVES,
) {
    val groups = mutableSetOf<TrackGroup>()
    val curves = mutableSetOf<ChannelCurve>()
    val lanes = mutableSetOf<SegmentLane>()
    private val focused = if (graph) controller.focusedCurves.toSet() else emptySet()
    private val terms = controller.trackSearchQuery.trim().let { if (it.isEmpty()) emptyList() else it.split(TrackWords) }
    private val keyed = controller.onlyKeyed
    private val time = if (controller.onlyAtPlayhead) controller.currentTime else null

    init {
        if (keyed || time != null) controller.observeKeys()
        controller.lanes.forEach { visit(it, terms, allowInsertion = true) }
        controller.groups.forEach { visit(it, terms, false) }
    }

    fun times(): Sequence<Float> = sequence {
        for (curve in curves) if (focused.isEmpty() || curve in focused) for (key in curve.keyframes) yield(key.time)
        for (lane in lanes) for (segment in lane.segments) {
            yield(segment.start)
            if (!lane.markers) yield(segment.end)
        }
    }

    private fun remaining(words: List<String>, label: String) =
        if (words.isEmpty()) words else words.filterNot { label.contains(it, ignoreCase = true) }

    private fun visit(lane: SegmentLane, words: List<String>, allowInsertion: Boolean): Boolean {
        if (graph || !lane.isShown) return false
        if (!lane.isPinned) {
            // Keep a place to insert the first clip or event without listing every empty actor lane.
            if (keyed && lane.segments.isEmpty() && !(allowInsertion && lane.menu != null)) return false
            if (time != null && lane.segments.none {
                    time >= it.start - ChannelCurve.KEY_TIME_EPSILON && time <= it.end + ChannelCurve.KEY_TIME_EPSILON
                }) return false
            val rest = remaining(words, lane.nameState)
            if (rest.isNotEmpty() && lane.segments.none { remaining(rest, it.label).isEmpty() }) return false
        }
        lanes += lane
        return true
    }

    private fun visit(group: TrackGroup, words: List<String>, pinned: Boolean): Boolean {
        val pin = pinned || group.isPinned
        val match = if (pin) emptyList() else remaining(words, group.nameState)
        var show = !graph && (group.isPinned || group.isListed && match.isEmpty() && !keyed && time == null)
        for (lane in group.lanes) if (visit(lane, match, group.belongsToSelection || pin)) show = true
        for (child in group.children) if (visit(child, match, pin)) show = true
        for (property in group.properties) {
            val keep = pin || property.isPinned
            if (!keep && !property.isListed) continue
            val rest = remaining(match, property.nameState)
            for (curve in property.curves) {
                if (graph && !curve.spec.supportsCurveEditor) continue
                if (!keep) {
                    if (!curve.isListed || keyed && curve.keyframes.isEmpty() && curve.expression.isBlank()) continue
                    if (time != null && curve.keyAt(time) == null) continue
                    if (remaining(rest, curve.name).isNotEmpty()) continue
                }
                curves += curve
                show = true
            }
        }
        if (show) groups += group
        return show
    }
}
