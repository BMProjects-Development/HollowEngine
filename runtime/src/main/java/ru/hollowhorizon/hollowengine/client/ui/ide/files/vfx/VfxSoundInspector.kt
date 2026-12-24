package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import ru.hollowhorizon.hollowengine.common.scene.*

import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.ui.inspector.AutoFields
import ru.hollowhorizon.hollowengine.client.ui.inspector.SoundSourceField
import ru.hollowhorizon.hollowengine.common.sounds.SoundPlayback
import ru.hollowhorizon.hollowengine.common.vfx.VfxSoundSpec

/** What a sound node plays and how loud, then how it plays, the same as any sound's. */
@Composable
internal fun SoundFields(document: VfxNodeEditing, state: VfxInspectorState, sound: ComponentConfig) {
    Folding(state, "sound", vfxText("section_sound"), VfxIcons.SOUND) {
        SoundSourceField(
            vfxText("sound_source"),
            vfxText("sound_source_hint"),
            sound[VfxSoundSpec::source],
            "vfx-sound-${document.fieldKey}",
            sound[VfxSoundSpec::playback]
        ) {
            document.replace(sound.with(VfxSoundSpec::source, it))
        }
        VfxValueRow(vfxText("sound_volume"), sound[VfxSoundSpec::volume], "volume", vfxText("sound_volume_hint")) {
            document.replace(sound.with(VfxSoundSpec::volume, it))
        }
        VfxValueRow(vfxText("sound_pitch"), sound[VfxSoundSpec::pitch], "pitch", vfxText("sound_pitch_hint")) {
            document.replace(sound.with(VfxSoundSpec::pitch, it))
        }
    }
    Folding(state, "sound_playback", vfxText("section_sound_playback"), VfxIcons.SOUND) {
        AutoFields(null, SoundPlayback.serializer().descriptor, sound[VfxSoundSpec::playback], "/vfx-sound-${document.fieldKey}") { edited ->
            document.replace(sound.with(VfxSoundSpec::playback, edited))
        }
    }
}
