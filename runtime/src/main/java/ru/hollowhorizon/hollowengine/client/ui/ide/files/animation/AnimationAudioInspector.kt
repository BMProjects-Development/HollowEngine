package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.Column
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdown
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.sounds.MediaSource
import ru.hollowhorizon.hollowengine.common.sounds.SoundPlayback
import ru.hollowhorizon.hollowengine.common.sounds.SoundSource
import ru.hollowhorizon.hollowengine.generated.Assets

internal fun audioInspectorTarget(session: AnimationTimelineSession, id: String, removed: () -> Unit): InspectorTarget {
    val lanes = session.audio
    return InspectorTarget(
        id = "anim-audio-$id",
        title = session.document.animation.locateSound(id)?.clip?.title() ?: animationText("audio"),
        icon = Assets.Hollowengine.Textures.Gui.Icons.Vfx.NODE_SOUND_ID,
        subtitle = animationText("audio"),
        history = session.timeline.history,
    ) {
        val (track, clip) = session.document.animation.locateSound(id) ?: return@InspectorTarget
        fun edit(key: String, change: (AudioPlacement) -> AudioPlacement) =
            lanes.editClip(id, "sound-$id-$key", change)
        Column(tags = listOf("insp-body")) {
            Section(animationText("audio_clip")) {
                SoundSourceField(null, null, clip.source.displayPath(), "sound-source-$id", clip.playback) { value ->
                    val source = runCatching { SoundSource.parse(value) }.getOrNull() ?: return@SoundSourceField
                    edit("source") { it.copy(source = source, trimIn = 0f, phase = 0f, loopLength = null,
                        length = if (source is SoundSource.Event) null else it.length ?: (session.document.animation.duration - it.start).coerceAtLeast(0.01f)) }
                }
                val wave = lanes.wave(clip.source)
                wave?.exceptionOrNull()?.let { Hint(animationText("audio_failed") + " " + it.message.orEmpty()) }
                if (clip.source is MediaSource.Url) Hint(animationText("audio_stream"))
                if (clip.source is SoundSource.Event && !soundExists(clip.source.displayPath())) Hint(animationText("audio_missing"))
                NumberRow(animationText("audio_start"), clip.start, "sound-start-$id", min = 0f, step = 0.01f) { next ->
                    edit("start") { it.copy(start = next) }
                }
                if (clip.source is SoundSource.Event) {
                    ToggleRow(animationText("audio_limit"), clip.length != null) { limit ->
                        edit("limit") { it.copy(length = if (limit) (session.document.animation.duration - it.start).coerceAtLeast(0.01f) else null) }
                    }
                }
                clip.length?.let { size ->
                    NumberRow(animationText("audio_length"), size, "sound-length-$id", min = 0.001f, step = 0.01f) { next ->
                        edit("length") { it.copy(length = next) }
                    }
                    if (clip.source is MediaSource) {
                        NumberRow(animationText("audio_trim"), clip.trimIn, "sound-trim-$id", min = 0f, step = 0.01f) { next ->
                            edit("trim") { it.copy(trimIn = next) }
                        }
                        val duration = wave?.getOrNull()?.duration?.toFloat()
                        ToggleRow(animationText("audio_repeat"), clip.loopLength != null) { loop ->
                            edit("loop") { it.copy(phase = 0f, loopLength = if (loop)
                                minOf(size * clip.playback.pitch, duration?.minus(it.trimIn) ?: Float.MAX_VALUE).coerceAtLeast(0.001f) else null) }
                        }
                        clip.loopLength?.let { period ->
                            NumberRow(animationText("audio_period"), period, "sound-repeat-$id", min = 0.001f, step = 0.01f) { next ->
                                edit("period") { it.copy(loopLength = next) }
                            }
                        }
                        if (duration != null && clip.trimIn + (clip.loopLength ?: size * clip.playback.pitch) > duration + 0.001f)
                            Hint(animationText("audio_short"))
                    }
                }
                Origin(session, "clip-$id", clip.origin, inherit = true) { next -> edit("origin") { it.copy(origin = next) } }
            }
            Section(animationText("audio_mix")) {
                ToggleRow(animationText("audio_curve"), clip.volumeCurve.isNotEmpty()) { enabled ->
                    edit("curve") {
                        val volume = it.playback.volume
                        val end = it.length ?: (session.document.animation.duration - it.start).coerceAtLeast(0.001f)
                        it.copy(volumeCurve = if (enabled) listOf(CurveKey(0f, volume), CurveKey(end, volume)) else emptyList())
                    }
                }
                val excluded = buildSet {
                    addAll(listOf("mode", "repeat", "fadeEachCycle", "doppler"))
                    if (clip.length == null) add("fadeOut")
                    if (clip.volumeCurve.isNotEmpty()) add("volume")
                    if ((clip.origin ?: track.origin).target == null) add("falloff")
                }
                AutoFields(null, SoundPlayback.serializer().descriptor, clip.playback, "audio/$id", excluded = excluded) { next ->
                    edit("playback") { it.copy(playback = next) }
                }
            }
            InspectorButton(animationText("audio_delete"), id = "audio-delete-$id") {
                lanes.edit { it.withoutSounds(setOf(id)) }
                removed()
            }
        }
    }
}

internal fun audioTrackInspector(session: AnimationTimelineSession, owner: SceneAddress): InspectorTarget {
    val lanes = session.audio
    val id = "audio-track-${owner.storageKey()}"
    return InspectorTarget(
        id = id,
        title = lanes.label(owner),
        icon = Assets.Hollowengine.Textures.Gui.Icons.VOLUME_ID,
        subtitle = animationText("audio_track"),
        history = session.timeline.history,
    ) {
        val tracks = session.document.animation.audio
        val track = tracks.firstOrNull { it.target == owner } ?: AnimationAudioTrack(owner)
        fun edit(key: String, change: (AnimationAudioTrack) -> AnimationAudioTrack) =
            lanes.edit("$id-$key") { it.editSoundTrack(owner, change) }

        Column(tags = listOf("insp-body")) {
            Section(animationText("audio_track")) {
                FieldLabel(animationText("audio_owner"), null)
                TargetMenu(session, "owner-$id", lanes.label(owner), emptyList(),
                    occupied = tracks.mapTo(mutableSetOf()) { it.target } - owner,
                ) { target -> lanes.moveTrack(owner, target) }
                NumberRow(animationText("audio_volume"), track.volume, "track-volume-$id", min = 0f, step = 0.01f) { next ->
                    edit("gain") { it.copy(volume = next) }
                }
                ToggleRow(animationText("audio_weight"), track.followWeight, help = animationText("audio_weight_hint")) { next ->
                    edit("weight") { it.copy(followWeight = next) }
                }
                Origin(session, id, track.origin, inherit = false) { next ->
                    edit("origin") { it.copy(origin = requireNotNull(next)) }
                }
            }
        }
    }
}

@Composable
private fun Origin(
    session: AnimationTimelineSession, id: String, origin: AudioOrigin?, inherit: Boolean, set: (AudioOrigin?) -> Unit,
) {
    FieldLabel(animationText("audio_origin"), null)
    val title = when {
        origin == null -> animationText("audio_inherit")
        origin.target == null -> animationText("audio_global")
        else -> session.audio.label(origin.target)
    }
    val choices = buildList {
        if (inherit) add(UiDropdownItem(animationText("audio_inherit")) { set(null) })
        add(UiDropdownItem(animationText("audio_global")) { set(AudioOrigin()) })
    }
    TargetMenu(session, "origin-$id", title, choices) { set(AudioOrigin(it)) }
    if (origin?.target != null) Vec3Row(animationText("audio_offset"), origin.offset, "offset-$id") { set(origin.copy(offset = it)) }
}

@Composable
private fun TargetMenu(
    session: AnimationTimelineSession, id: String, title: String, choices: List<UiDropdownItem>,
    occupied: Set<SceneAddress> = emptySet(), pick: (SceneAddress) -> Unit,
) {
    var open by remember(id) { mutableStateOf(false) }
    val items = if (!open) emptyList() else buildList {
        addAll(choices)
        fun offer(address: SceneAddress) {
            val label = session.audio.label(address)
            if (address in occupied) add(UiDropdownItem(label, enabled = false))
            else add(UiDropdownItem(label) { pick(address) })
        }
        fun visit(node: SceneObject?, path: SceneAddress) {
            offer(path)
            if (node == null || node.isRemoved || node.scene.isClosed) return
            node.children.forEach { visit(it, path.child(it.name)) }
        }
        visit(session.currentSceneRoot(), SceneAddress.self())
        for ((actor, root) in session.actorRoots) visit(root, SceneAddress.external(actor))
    }
    UiDropdown("audio-target-$id", title, open, { open = it }, items, search = animationText("audio_target"))
}
