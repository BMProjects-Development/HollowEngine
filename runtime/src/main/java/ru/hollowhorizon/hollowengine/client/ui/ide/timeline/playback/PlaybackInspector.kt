package ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback

import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.generated.Assets

internal fun playbackInspectorTarget(
    lanes: PlaybackLanes,
    pick: PlaybackPick,
    eventHint: String,
    history: UndoHistory? = null,
    onRemoved: () -> Unit,
): InspectorTarget = InspectorTarget(
    id = "playback-event-${pick.index}",
    title = lanes.events.getOrNull(pick.index)?.name.orEmpty(),
    icon = Assets.Hollowengine.Textures.Gui.Icons.Timeline.KEY_ADD_ID,
    subtitle = playbackText("event"),
    history = history,
) { EventFields(lanes, pick.index, eventHint, onRemoved) }

@Composable
private fun EventFields(lanes: PlaybackLanes, index: Int, hint: String, onRemoved: () -> Unit) {
    val event = lanes.events.getOrNull(index) ?: return Hint(playbackText("event_removed"))
    Column(tags = listOf("insp-body")) {
        Section(playbackText("event"), help = hint) {
            NameRow(playbackText("name"), event.name) { value -> lanes.editEvent(index) { it.copy(name = value) } }
            NumberRow(playbackText("time"), event.time, min = 0f) { value -> lanes.editEvent(index) { it.copy(time = value) } }
        }
        InspectorButton(playbackText("remove_event"), tags = listOf("danger")) {
            lanes.removeEvent(index)
            onRemoved()
        }
    }
}
