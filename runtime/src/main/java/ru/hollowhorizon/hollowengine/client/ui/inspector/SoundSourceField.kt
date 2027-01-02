package ru.hollowhorizon.hollowengine.client.ui.inspector

import androidx.compose.runtime.*
import net.minecraft.client.Minecraft
import ru.hollowhorizon.hollowengine.client.sounds.ClientSounds
import ru.hollowhorizon.hollowengine.client.sounds.ManagedSound
import ru.hollowhorizon.hollowengine.client.sounds.SoundDecoders
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.sounds.MediaSource
import ru.hollowhorizon.hollowengine.common.sounds.SoundMode
import ru.hollowhorizon.hollowengine.common.sounds.SoundPlayback
import ru.hollowhorizon.hollowengine.common.sounds.SoundSource
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

/**
 * A sound typed by name, offered among the sound events and the sound files there are, checked against them, and
 * listened to with the button beside it as [playback] would play it, around the listener.
 */
@Composable
fun SoundSourceField(
    label: String?,
    description: String?,
    value: String,
    id: String,
    playback: SoundPlayback = SoundPlayback(),
    onChange: (String) -> Unit,
) {
    Column(tags = listOf("insp-field")) {
        if (label != null) FieldLabel(label, description)
        Row(tags = listOf("insp-input-row")) {
            Column(modifier = Modifier.size(0.px, UiLength.Fit).grow(1f)) {
                AssetPathField(
                    value = value,
                    label = label.orEmpty(),
                    id = id,
                    candidates = ::soundCandidates,
                    exists = ::soundExists,
                    picker = {
                        val host = LocalInspectorHost.current
                        if (host?.canPickAssets == true) {
                            InspectorIconButton(InspectorIcons.FOLDER, InspectorLang.pick, tags = listOf("insp-pick-button")) {
                                host.pickSound(label.orEmpty(), value, playback, onChange)
                            }
                        }
                    },
                    onChange = onChange,
                )
            }
            SoundAuditionButton(value, playback)
        }
    }
}

/** Plays [value] as [playback] would, around the listener, and stops it on a second press. */
@Composable
fun SoundAuditionButton(value: String, playback: SoundPlayback = SoundPlayback()) {
    val audition = rememberSoundAudition()
    val playing = audition.current == value
    InspectorIconButton(
        if (playing) STOP_ICON else PLAY_ICON,
        if (playing) Lang.Hollowengine.Gui.Inspector.Sound.STOP.lang else Lang.Hollowengine.Gui.Inspector.Sound.LISTEN.lang,
        active = playing,
    ) { audition.toggle(value, playback) }
}

internal class SoundAudition {
    private var active: ManagedSound? = null
    var current by mutableStateOf<String?>(null)
        private set

    fun toggle(path: String, playback: SoundPlayback) {
        val source = runCatching { SoundSource.parse(path) }.getOrNull() ?: return
        Minecraft.getInstance().execute {
            val same = active?.input == source
            release()
            if (!same) {
                val sound = ClientSounds.play(source, playback.copy(mode = SoundMode.GLOBAL), pauseWithGame = false)
                active = sound
                current = path
                sound.onEnd = {
                    if (active === sound) {
                        active = null
                        current = null
                    }
                }
            }
        }
    }

    fun stop() = Minecraft.getInstance().execute { release() }

    private fun release() {
        active?.let { ClientSounds.stop(it.id, 0f) }
        active = null
        current = null
    }
}

@Composable
internal fun rememberSoundAudition(): SoundAudition {
    val player = remember { SoundAudition() }
    DisposableEffect(player) { onDispose { player.stop() } }
    return player
}

/** The sound events of the loaded packs, and the sound files the decoders read. */
internal fun soundCandidates(host: InspectorHost): List<String> {
    val events = Minecraft.getInstance().soundManager.availableSounds.map { it.toString() }
    val files = host.assets((SoundSource.fileExtensions + SoundDecoders.extensions).map { ".$it" })
    return (events + files).distinct().sorted()
}

/** Whether [value] names a sound event that is registered or a sound file that is there. */
internal fun soundExists(value: String): Boolean {
    val source = runCatching { SoundSource.parse(value) }.getOrNull() ?: return false
    return when (source) {
        is SoundSource.Event -> Minecraft.getInstance().soundManager.getSoundEvent(source.id) != null
        is MediaSource.Resource -> resourceExists(source.id.toString())
        else -> true
    }
}

internal const val PLAY_ICON = Assets.Hollowengine.Textures.Gui.Icons.PLAY_ID
internal const val STOP_ICON = Assets.Hollowengine.Textures.Gui.Icons.STOP_SVG_ID
