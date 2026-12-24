package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorIcons
import ru.hollowhorizon.hollowengine.client.ui.widgets.Button
import ru.hollowhorizon.hollowengine.client.ui.widgets.IconButton
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress

@Composable
internal fun AudioLaneControls(session: AnimationTimelineSession, owner: SceneAddress) {
    val lanes = session.audio
    val id = "audio-${owner.storageKey()}"
    val tags = listOf("timeline-audio-toggle")
    Button("M", "$id-mute", active = lanes.muted(owner), tooltip = animationText("audio_mute"), tags = tags) {
        lanes.toggleMute(owner)
    }
    Button("S", "$id-solo", active = lanes.soloed(owner), tooltip = animationText("audio_solo"), tags = tags) {
        lanes.toggleSolo(owner)
    }
    if (session.document.readOnly) return
    IconButton(
        InspectorIcons.ADD, animationText("audio_add"), id = "$id-add", tags = listOf("timeline-row-toggle"),
    ) { lanes.pick(owner, session.time) }
}
