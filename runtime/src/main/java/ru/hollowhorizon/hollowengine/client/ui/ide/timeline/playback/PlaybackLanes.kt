package ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback

import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.SegmentLane
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineSegment
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.playback.TimelineEvent
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.generated.Lang

internal data class PlaybackPick(val index: Int)

internal class PlaybackLanes(
    private val read: () -> List<TimelineEvent>,
    private val edit: (label: String, mergeKey: String?, change: (List<TimelineEvent>) -> List<TimelineEvent>) -> Unit,
) {
    val events get() = read()
    var onPick: ((PlaybackPick?) -> Unit)? = null
    val eventLane = SegmentLane("events", playbackText("lane_events"), markers = true)
    val lanes = listOf(eventLane)

    init {
        eventLane.isListed = events.isNotEmpty()
        eventLane.onEdit = { segment -> segment.index()?.let { index -> editEvent(index) { it.copy(time = segment.start) } } }
        eventLane.onSelect = { segment -> onPick?.invoke(segment?.index()?.let(::PlaybackPick)) }
        eventLane.menu = ::eventMenu
    }

    fun refresh() {
        eventLane.segments.clear()
        events.forEachIndexed { index, event ->
            eventLane.segments += TimelineSegment("$INDEXED$index", event.time, 0f, event.name, EventColor)
        }
    }

    fun addEvent(time: Float) {
        eventLane.isListed = true
        edit(Lang.Hollowengine.Gui.Playback.ADD_EVENT, null) { parts ->
            parts + TimelineEvent(time, freeName(parts.map { it.name }, "event"))
        }
    }

    fun editEvent(index: Int, change: (TimelineEvent) -> TimelineEvent) {
        edit(Lang.Hollowengine.Gui.Playback.EDIT_EVENT, "event-$index") { parts ->
            parts.mapIndexed { at, event -> if (at == index) change(event) else event }
        }
    }

    fun removeEvent(index: Int) {
        edit(Lang.Hollowengine.Gui.Playback.REMOVE_EVENT, null) { parts ->
            parts.filterIndexed { at, _ -> at != index }
        }
    }

    private fun eventMenu(time: Float, segment: TimelineSegment?): List<UiDropdownItem> {
        val index = segment?.index() ?: return listOf(UiDropdownItem(playbackText("add_event")) { addEvent(time) })
        return listOf(UiDropdownItem(playbackText("remove_event")) { removeEvent(index) })
    }

    private fun TimelineSegment.index(): Int? = id.removePrefix(INDEXED).toIntOrNull()

    private companion object {
        const val INDEXED = "at-"

        val EventColor = Color("E06C75")
    }
}

/** [base] with the first number after it that none of [taken] has. */
private fun freeName(taken: List<String>, base: String): String {
    var index = taken.size + 1
    while ("$base$index" in taken) index++
    return "$base$index"
}

internal fun playbackKey(name: String): String = "hollowengine.gui.playback.$name"

internal fun playbackText(name: String): String = playbackKey(name).lang
