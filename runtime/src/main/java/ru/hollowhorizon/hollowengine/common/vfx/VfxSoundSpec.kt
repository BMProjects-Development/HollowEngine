package ru.hollowhorizon.hollowengine.common.vfx

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.vfx.VfxSoundNode
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.Runtime
import ru.hollowhorizon.hollowengine.common.sounds.SoundPlayback
import ru.hollowhorizon.hollowengine.common.vfx.VfxAnimatables.scalar

/**
 * A sound the effect plays where the node is, from the moment the node turns on. It keeps time with the effect: it
 * stands while the effect is held and goes where a preview's playhead goes.
 *
 * [volume] and [pitch] multiply those of [playback], and are the place for expressions and timeline tracks.
 */
@Serializable
@Registerable
@Syncable
@Runtime(VfxSoundNode::class, LogicalSide.CLIENT)
@EditorName("hollowengine.gui.vfx.node_sound")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_sound.svg")
@SerialName("hollowengine:vfx/sound")
data class VfxSoundSpec(
    val source: String = "",
    val volume: VfxValue = VfxValue.ONE,
    val pitch: VfxValue = VfxValue.ONE,
    val playback: SoundPlayback = SoundPlayback(),
) : VfxNodeSpec() {
    override fun expressions(): List<String> = volume.sources() + pitch.sources()

    override fun animatables(): List<VfxAnimatable> = listOf(
        scalar(VfxProperty.SOUND_VOLUME, "sound_volume", volume),
        scalar(VfxProperty.SOUND_PITCH, "sound_pitch", pitch),
    )
}
