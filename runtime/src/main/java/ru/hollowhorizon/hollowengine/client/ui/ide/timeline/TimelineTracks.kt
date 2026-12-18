package ru.hollowhorizon.hollowengine.client.ui.ide.timeline

/** One filter for the track list and commands that also reach inside collapsed groups. */
internal class TimelineTracks(
    controller: TimelineController,
    private val graph: Boolean = controller.viewMode == TimelineViewMode.CURVES,
) {
    val groups = mutableSetOf<TrackGroup>()
    val curves = mutableSetOf<ChannelCurve>()
    val lanes = mutableSetOf<SegmentLane>()
    private val query = controller.trackSearchQuery.trim()
    private val keyed = controller.onlyKeyed
    private val time = if (controller.onlyAtPlayhead) controller.currentTime else null

    init {
        if (keyed || time != null) controller.observeKeys()
        controller.lanes.forEach { visit(it, false) }
        controller.groups.forEach { visit(it, false, false) }
    }

    fun times(): Sequence<Float> = sequence {
        for (curve in curves) for (key in curve.keyframes) yield(key.time)
        for (lane in lanes) for (segment in lane.segments) {
            yield(segment.start)
            if (!lane.markers) yield(segment.end)
        }
    }

    private fun matches(label: String) = query.isEmpty() || label.contains(query, ignoreCase = true)

    private fun visit(lane: SegmentLane, matched: Boolean): Boolean {
        if (graph || !lane.isShown) return false
        if (!lane.isPinned) {
            if (keyed && lane.segments.isEmpty()) return false
            if (time != null && lane.segments.none {
                    time >= it.start - ChannelCurve.KEY_TIME_EPSILON && time <= it.end + ChannelCurve.KEY_TIME_EPSILON
                }) return false
            if (!matched && !matches(lane.nameState) && lane.segments.none { matches(it.label) }) return false
        }
        lanes += lane
        return true
    }

    private fun visit(group: TrackGroup, matched: Boolean, pinned: Boolean): Boolean {
        val pin = pinned || group.isPinned
        val match = matched || pin || matches(group.nameState)
        var show = !graph && (group.isPinned || group.isListed && match && !keyed && time == null)
        for (lane in group.lanes) if (visit(lane, match)) show = true
        for (child in group.children) if (visit(child, match, pin)) show = true
        for (property in group.properties) {
            val keep = pin || property.isPinned
            if (!keep && !property.isListed) continue
            val propertyMatch = match || matches(property.nameState)
            for (curve in property.curves) {
                if (graph && !curve.spec.supportsCurveEditor) continue
                if (!keep) {
                    if (!curve.isListed || keyed && curve.keyframes.isEmpty()) continue
                    if (time != null && curve.keyAt(time) == null) continue
                    if (!propertyMatch && !matches("${property.nameState} ${curve.name}")) continue
                }
                curves += curve
                show = true
            }
        }
        if (show) groups += group
        return show
    }
}
