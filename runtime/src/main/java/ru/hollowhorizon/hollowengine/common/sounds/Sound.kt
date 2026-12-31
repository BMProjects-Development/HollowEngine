package ru.hollowhorizon.hollowengine.common.sounds

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.scene.AllowMultiple
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.RequiresExtension
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace

private const val LANG = "hollowengine.gui.sound_attachment"

/**
 * A sound that plays where it hangs: at a point of a bone, or through [areas] around it, as music that fills a
 * house and fades out past its walls.
 */
@Registerable
@AllowMultiple
@Syncable
@SerialName("hollowengine:rig/sound")
@EditorName("hollowengine.gui.rig_editor.kind_sound")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_sound.svg")
@EditorCategory("hollowengine.gui.component_categories.effects")
@RequiresExtension(SceneWorldSpace::class)
class Sound(
    @EditorName("$LANG.source")
    @EditorWidget(EditorWidgets.SOUND_SOURCE)
    @EditorNotAnimated
    var source: String = "",
    @EditorName("$LANG.auto_play")
    @EditorNotAnimated
    var autoPlay: Boolean = true,
    @EditorName("$LANG.playback")
    var playback: SoundPlayback = SoundPlayback(),
    @EditorName("$LANG.areas")
    @EditorDescription("$LANG.areas.hint")
    var areas: List<SoundArea> = emptyList(),
    @EditorHidden
    @EditorNotAnimated
    var clock: Float? = null,
    @EditorHidden
    @EditorNotAnimated
    var playing: Boolean = true,
) : Component()

