package ru.hollowhorizon.hollowengine.common.sounds

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.scene.AllowMultiple
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.RequiresExtension
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang


/**
 * A sound that plays where it hangs: at a point of a bone, or through [areas] around it, as music that fills a
 * house and fades out past its walls.
 */
@Registerable
@AllowMultiple
@Syncable
@SerialName("hollowengine:rig/sound")
@EditorName(Lang.Hollowengine.Gui.RigEditor.KIND_SOUND)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Vfx.NODE_SOUND_ID)
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.EFFECTS)
@RequiresExtension(SceneWorldSpace::class)
class Sound(
    @EditorName(Lang.Hollowengine.Gui.SoundAttachment.SOURCE)
    @EditorWidget(EditorWidgets.SOUND_SOURCE)
    @EditorNotAnimated
    var source: String = "",
    @EditorName(Lang.Hollowengine.Gui.SoundAttachment.AUTO_PLAY)
    @EditorNotAnimated
    var autoPlay: Boolean = true,
    @EditorName(Lang.Hollowengine.Gui.SoundAttachment.PLAYBACK)
    var playback: SoundPlayback = SoundPlayback(),
    @EditorName(Lang.Hollowengine.Gui.SoundAttachment.AREAS)
    @EditorDescription(Lang.Hollowengine.Gui.SoundAttachment.Areas.HINT)
    var areas: List<SoundArea> = emptyList(),
    @EditorHidden
    @EditorNotAnimated
    var clock: Float? = null,
    @EditorHidden
    @EditorNotAnimated
    var playing: Boolean = true,
) : Component()

