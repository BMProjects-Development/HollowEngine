package ru.hollowhorizon.hollowengine.common.vfx

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.sounds.SoundPlayback
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

/**
 * A sound the effect plays where the node is, from the moment the node turns on. It keeps time with the effect: it
 * stands while the effect is held and goes where a preview's playhead goes.
 *
 * [volume] and [pitch] multiply those of [playback], and are the place for expressions and timeline tracks.
 */
@Registerable
@Syncable
@EditorName(Lang.Hollowengine.Gui.Vfx.NODE_SOUND)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Vfx.NODE_SOUND_ID)
@SerialName("hollowengine:vfx/sound")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.EFFECTS)
class VfxSoundSpec(
    var source: String = "",
    var volume: VfxValue = VfxValue.ONE,
    var pitch: VfxValue = VfxValue.ONE,
    var playback: SoundPlayback = SoundPlayback(),
) : VfxNodeSpec() {
    override fun expressions(): List<String> = volume.sources() + pitch.sources()
}
