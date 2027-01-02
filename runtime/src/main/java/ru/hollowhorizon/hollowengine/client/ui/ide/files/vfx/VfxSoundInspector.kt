package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.*

import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.ui.inspector.AutoFields
import ru.hollowhorizon.hollowengine.client.ui.inspector.SoundSourceField
import ru.hollowhorizon.hollowengine.common.sounds.SoundPlayback
import ru.hollowhorizon.hollowengine.common.vfx.VfxSoundSpec
import ru.hollowhorizon.hollowengine.generated.Lang

/** What a sound node plays and how loud, then how it plays, the same as any sound's. */
@Composable
internal fun SoundFields(document: VfxNodeEditing, state: VfxInspectorState, sound: ComponentConfig) {
    Folding(state, "sound", Lang.Hollowengine.Gui.Vfx.SECTION_SOUND.lang, VfxIcons.SOUND) {
        SoundSourceField(
            Lang.Hollowengine.Gui.Vfx.SOUND_SOURCE.lang,
            Lang.Hollowengine.Gui.Vfx.SOUND_SOURCE_HINT.lang,
            sound[VfxSoundSpec::source],
            "vfx-sound-${document.fieldKey}",
            sound[VfxSoundSpec::playback]
        ) {
            document.replace(sound.with(VfxSoundSpec::source, it))
        }
        VfxValueRow(Lang.Hollowengine.Gui.Vfx.SOUND_VOLUME.lang, sound[VfxSoundSpec::volume], "volume", Lang.Hollowengine.Gui.Vfx.SOUND_VOLUME_HINT.lang) {
            document.replace(sound.with(VfxSoundSpec::volume, it))
        }
        VfxValueRow(Lang.Hollowengine.Gui.Vfx.SOUND_PITCH.lang, sound[VfxSoundSpec::pitch], "pitch", Lang.Hollowengine.Gui.Vfx.SOUND_PITCH_HINT.lang) {
            document.replace(sound.with(VfxSoundSpec::pitch, it))
        }
    }
    Folding(state, "sound_playback", Lang.Hollowengine.Gui.Vfx.SECTION_SOUND_PLAYBACK.lang, VfxIcons.SOUND) {
        AutoFields(null, SoundPlayback.serializer().descriptor, sound[VfxSoundSpec::playback], "/vfx-sound-${document.fieldKey}") { edited ->
            document.replace(sound.with(VfxSoundSpec::playback, edited))
        }
    }
}
