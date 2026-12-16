package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.ui.inspector.AutoFields
import ru.hollowhorizon.hollowengine.client.ui.inspector.SoundSourceField
import ru.hollowhorizon.hollowengine.common.scene.edited
import ru.hollowhorizon.hollowengine.common.sounds.SoundPlayback
import ru.hollowhorizon.hollowengine.common.vfx.VfxSoundSpec

/** What a sound node plays and how loud, then how it plays, the same as any sound's. */
@Composable
internal fun SoundFields(document: VfxNodeEditing, state: VfxInspectorState, sound: VfxSoundSpec) {
    Folding(state, "sound", vfxText("section_sound"), VfxIcons.SOUND) {
        SoundSourceField(
            vfxText("sound_source"),
            vfxText("sound_source_hint"),
            sound.source,
            "vfx-sound-${document.fieldKey}",
            sound.playback
        ) {
            document.replace(sound.edited { source = it })
        }
        VfxValueRow(vfxText("sound_volume"), sound.volume, "volume", vfxText("sound_volume_hint")) {
            document.replace(sound.edited { volume = it })
        }
        VfxValueRow(vfxText("sound_pitch"), sound.pitch, "pitch", vfxText("sound_pitch_hint")) {
            document.replace(sound.edited { pitch = it })
        }
    }
    Folding(state, "sound_playback", vfxText("section_sound_playback"), VfxIcons.SOUND) {
        AutoFields(null, SoundPlayback.serializer().descriptor, sound.playback, "/vfx-sound-${document.fieldKey}") { edited ->
            document.replace(sound.edited { playback = edited })
        }
    }
}
