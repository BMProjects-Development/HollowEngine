package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.*
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineController.SegmentPick
import ru.hollowhorizon.hollowengine.common.animation.AnimationClipPlacement
import ru.hollowhorizon.hollowengine.common.playback.*
import java.util.UUID

/** A single clipboard and time origin across animation lanes. */
internal class AnimationSegmentActions(private val session: AnimationTimelineSession) : SegmentActions {
    private val document get() = session.document
    private val timeline get() = session.timeline
    private val clips get() = session.clips
    private val events get() = session.playback.eventLane
    private val sections get() = session.playback.sectionLane

    private class Selection(
        val clips: List<AnimationClipPlacement>,
        val events: Map<Int, TimelineEvent>,
        val sections: List<PlaybackSection>,
    ) {
        val start = listOfNotNull(clips.minOfOrNull { it.start }, events.values.minOfOrNull { it.time },
            sections.minOfOrNull { it.start }).min()
        val end = listOfNotNull(clips.maxOfOrNull { it.end }, events.values.maxOfOrNull { it.time },
            sections.maxOfOrNull { it.end }).max()
    }

    private var clipboard: Selection? = null
    override val hasClipboard get() = clipboard != null
    override fun clearClipboard() { clipboard = null }

    private fun selection(picks: List<SegmentPick>): Selection? {
        val asset = document.animation
        val selectedClips = picks.filter { clips.isClipLane(it.lane) }.mapNotNull { clips.clipById(it.segment.id) }
        val selectedSections = picks.filter { it.lane === sections }.mapNotNull { pick ->
            asset.sections.find { it.id == pick.segment.id }
        }
        val selectedEvents = picks.filter { it.lane === events }.associate { pick ->
            val index = events.segments.indexOf(pick.segment)
            index to (asset.events.getOrNull(index) ?: return null)
        }
        if (picks.isEmpty() || selectedClips.size + selectedSections.size + selectedEvents.size != picks.size) return null
        return Selection(selectedClips, selectedEvents, selectedSections)
    }

    override fun copy(picks: List<SegmentPick>): Boolean {
        clipboard = selection(picks) ?: return false
        return true
    }

    override fun cut(picks: List<SegmentPick>): Boolean = copy(picks) && delete(picks)

    override fun delete(picks: List<SegmentPick>): Boolean {
        val selected = selection(picks) ?: return false
        document.edit(label = TimelineEdits.DELETE_KEYS) { asset ->
            asset.copy(
                clips = asset.clips - selected.clips.toSet(),
                events = asset.events.filterIndexed { index, _ -> index !in selected.events },
                sections = asset.sections - selected.sections.toSet(),
            )
        }
        timeline.clearSelection()
        session.sync()
        return true
    }

    override fun paste(atTime: Float): Boolean = clipboard?.let { insert(it, atTime, TimelineEdits.PASTE_KEYS) } ?: false

    override fun duplicate(picks: List<SegmentPick>): Boolean {
        val selected = selection(picks) ?: return false
        val next = selected.start + (TimelineSnap.frame ?: 0.05f)
        return insert(selected, maxOf(next, selected.end), TimelineEdits.DUPLICATE_KEYS)
    }

    private fun insert(selection: Selection, at: Float, label: UndoLabel): Boolean {
        val asset = document.animation
        val shift = insertionShift(selection, at.coerceAtLeast(0f) - selection.start, asset.sections)
        val names = asset.events.mapTo(mutableSetOf()) { it.name }
        val remap = mutableMapOf<String, String>()
        val addedEvents = selection.events.toSortedMap().values.map {
            val name = names.unique(it.name)
            remap[it.name] = name
            it.copy(time = it.time + shift, name = name)
        }
        fun retarget(rule: PlaybackRule): PlaybackRule {
            if (rule.action != PlaybackAction.JUMP) return rule
            return rule.copy(event = remap[rule.event] ?: rule.event)
        }
        val ids = asset.sections.mapTo(mutableSetOf()) { it.id }
        val addedSections = selection.sections.map {
            it.copy(id = ids.unique(it.id), start = it.start + shift, end = it.end + shift,
                before = it.before.map(::retarget), after = it.after.map(::retarget))
        }
        val addedClips = selection.clips.map { it.copy(id = UUID.randomUUID().toString(), start = it.start + shift) }
        document.edit(label = label) {
            it.copy(
                clips = it.clips + addedClips,
                events = it.events + addedEvents,
                sections = (it.sections + addedSections).sortedBy { section -> section.start },
                duration = maxOf(it.duration, selection.end + shift),
            )
        }
        addedClips.forEach(clips::reveal)
        if (addedEvents.isNotEmpty()) events.isListed = true
        if (addedSections.isNotEmpty()) sections.isListed = true
        session.sync()
        val picks = buildList {
            for (lane in clips.allLanes) for (segment in lane.segments) {
                if (addedClips.any { it.id == segment.id }) add(SegmentPick(lane, segment))
            }
            for (segment in sections.segments) {
                if (addedSections.any { it.id == segment.id }) add(SegmentPick(sections, segment))
            }
            for (segment in events.segments.drop(asset.events.size)) add(SegmentPick(events, segment))
        }
        timeline.selectSegments(picks, additive = false)
        return true
    }

    /** A collision excludes an interval of offsets for the entire selection. Touching edges are legal. */
    private fun insertionShift(selection: Selection, requested: Float, occupied: List<PlaybackSection>): Float {
        val conflicts = selection.sections.flatMap { incoming ->
            occupied.map { existing -> (existing.start - incoming.end)..(existing.end - incoming.start) }
        }.sortedBy { it.start }
        var shift = requested
        for (interval in conflicts) {
            if (shift <= interval.start) break
            shift = maxOf(shift, interval.endInclusive)
        }
        return shift
    }

    private fun MutableSet<String>.unique(base: String): String {
        if (add(base)) return base
        var suffix = 2
        while (!add("${base}_$suffix")) suffix++
        return "${base}_$suffix"
    }

    override fun commitBatch(picks: List<SegmentPick>): Boolean {
        val clipEdits = picks.filter { clips.isClipLane(it.lane) }.associate { it.segment.id to it.segment }
        val eventEdits = picks.filter { it.lane === events }.associate { events.segments.indexOf(it.segment) to it.segment.start }
        val sectionEdits = picks.filter { it.lane === sections }.associate { it.segment.id to it.segment }
        val updated = document.animation.sections.map { section ->
            val seg = sectionEdits[section.id] ?: return@map section
            section.copy(start = seg.start, end = seg.end)
        }.sortedBy { it.start }
        if (updated.zipWithNext().any { (a, b) -> a.end > b.start }) {
            session.refreshSegments()
            return true
        }
        document.history.transaction {
            document.edit(label = TimelineEdits.MOVE_KEYS) { asset ->
                asset.copy(
                    clips = asset.clips.map { clip ->
                        clipEdits[clip.id]?.let { clips.applySegmentToPlacement(clip, it) } ?: clip
                    },
                    events = asset.events.mapIndexed { i, event -> eventEdits[i]?.let { event.copy(time = it) } ?: event },
                    sections = updated,
                    duration = maxOf(asset.duration, picks.maxOfOrNull { it.segment.end } ?: 0f),
                )
            }
            picks.filter { it.lane !== events && it.lane !== sections && !clips.isClipLane(it.lane) }
                .forEach { it.lane.onEdit?.invoke(it.segment) }
        }
        session.sync()
        return true
    }
}
