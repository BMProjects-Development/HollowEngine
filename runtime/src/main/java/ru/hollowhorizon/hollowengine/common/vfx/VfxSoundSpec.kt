package ru.hollowhorizon.hollowengine.common.vfx

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.sounds.SoundPlayback

/**
 * A sound the effect plays where the node is, from the moment the node turns on. It keeps time with the effect: it
 * stands while the effect is held and goes where a preview's playhead goes.
 *
 * [volume] and [pitch] multiply those of [playback], and are the place for expressions and timeline tracks.
 */
@Registerable
@Syncable
@EditorName("hollowengine.gui.vfx.node_sound")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_sound.svg")
@SerialName("hollowengine:vfx/sound")
@EditorCategory("hollowengine.gui.component_categories.effects")
class VfxSoundSpec(
    var source: String = "",
    var volume: VfxValue = VfxValue.ONE,
    var pitch: VfxValue = VfxValue.ONE,
    var playback: SoundPlayback = SoundPlayback(),
) : VfxNodeSpec() {
    override fun expressions(): List<String> = volume.sources() + pitch.sources()
}
