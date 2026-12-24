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

    private class Selection(
        val clips: List<AnimationClipPlacement>,
        val events: Map<Int, TimelineEvent>,
        val sounds: List<LocatedAudio>,
    ) {
        val start = listOfNotNull(sounds.minOfOrNull { it.clip.start }, clips.minOfOrNull { it.start }, events.values.minOfOrNull { it.time }).min()
        val end = listOfNotNull(sounds.maxOfOrNull { it.clip.end }, clips.maxOfOrNull { it.end }, events.values.maxOfOrNull { it.time }).max()
    }

    private var clipboard: Selection? = null
    override val hasClipboard get() = clipboard != null
    override fun clearClipboard() { clipboard = null }

    private fun selection(picks: List<SegmentPick>): Selection? {
        val asset = document.animation
        val selectedClips = picks.filter { clips.isClipLane(it.lane) }.mapNotNull { clips.clipById(it.segment.id) }
        val selectedEvents = picks.filter { it.lane === events }.associate { pick ->
            val index = events.segments.indexOf(pick.segment)
            index to (asset.events.getOrNull(index) ?: return null)
        }
        val sounds = picks.filter { session.audio.target(it.lane) != null }.mapNotNull { asset.locateSound(it.segment.id) }
        if (picks.isEmpty() || selectedClips.size + selectedEvents.size + sounds.size != picks.size) return null
        return Selection(selectedClips, selectedEvents, sounds)
    }

    override fun copy(picks: List<SegmentPick>): Boolean {
        clipboard = selection(picks) ?: return false
        return true
    }

    override fun cut(picks: List<SegmentPick>): Boolean = copy(picks) && delete(picks)

    override fun delete(picks: List<SegmentPick>): Boolean {
        val selected = selection(picks) ?: return false
        document.edit(label = TimelineEdits.DELETE_KEYS) { asset ->
            asset.withoutSounds(selected.sounds.mapTo(hashSetOf()) { it.clip.id }).copy(
                clips = asset.clips - selected.clips.toSet(),
                events = asset.events.filterIndexed { index, _ -> index !in selected.events },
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
        val shift = at.coerceAtLeast(0f) - selection.start
        val names = asset.events.mapTo(mutableSetOf()) { it.name }
        val addedEvents = selection.events.toSortedMap().values.map {
            val name = names.unique(it.name)
            it.copy(time = it.time + shift, name = name)
        }
        val addedClips = selection.clips.map { it.copy(id = UUID.randomUUID().toString(), start = it.start + shift) }
        val sounds = selection.sounds.map { (track, clip) ->
            LocatedAudio(track, clip.copy(id = UUID.randomUUID().toString(), start = clip.start + shift))
        }
        document.edit(label = label) {
            it.copy(
                clips = it.clips + addedClips,
                events = it.events + addedEvents,
                duration = maxOf(it.duration, selection.end + shift),
            ).let { base -> sounds.fold(base) { data, item -> data.withSound(item.track, item.clip) } }
        }
        addedClips.forEach(clips::reveal)
        if (addedEvents.isNotEmpty()) events.isListed = true
        session.sync()
        val picks = buildList {
            for (lane in session.audio.lanes) for (segment in lane.segments) {
                if (sounds.any { it.clip.id == segment.id }) add(SegmentPick(lane, segment))
            }
            for (lane in clips.allLanes) for (segment in lane.segments) {
                if (addedClips.any { it.id == segment.id }) add(SegmentPick(lane, segment))
            }
            for (segment in events.segments.drop(asset.events.size)) add(SegmentPick(events, segment))
        }
        timeline.selectSegments(picks, additive = false)
        return true
    }

    private fun MutableSet<String>.unique(base: String): String {
        if (add(base)) return base
        var suffix = 2
        while (!add("${base}_$suffix")) suffix++
        return "${base}_$suffix"
    }

    override fun commitBatch(picks: List<SegmentPick>): Boolean {
        val clipEdits = picks.filter { clips.isClipLane(it.lane) }.associate { it.segment.id to it.segment }
        val soundEdits = picks.filter { session.audio.target(it.lane) != null }.associate { it.segment.id to it.segment }
        val eventEdits = picks.filter { it.lane === events }.associate { events.segments.indexOf(it.segment) to it.segment.start }
        document.history.transaction {
            document.edit(label = TimelineEdits.MOVE_KEYS) { asset ->
                asset.copy(
                    audio = asset.audio.map { track ->
                        track.copy(clips = track.clips.map { clip -> soundEdits[clip.id]?.let(clip::edited) ?: clip })
                    },
                    clips = asset.clips.map { clip ->
                        clipEdits[clip.id]?.let { clips.applySegmentToPlacement(clip, it) } ?: clip
                    },
                    events = asset.events.mapIndexed { i, event -> eventEdits[i]?.let { event.copy(time = it) } ?: event },
                    duration = maxOf(asset.duration, picks.maxOfOrNull { it.segment.end } ?: 0f),
                )
            }
            picks.filter { it.lane !== events && !clips.isClipLane(it.lane) && session.audio.target(it.lane) == null }
                .forEach { it.lane.onEdit?.invoke(it.segment) }
        }
        session.sync()
        return true
    }
}
