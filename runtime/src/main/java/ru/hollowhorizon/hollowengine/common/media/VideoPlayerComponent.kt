package ru.hollowhorizon.hollowengine.common.media

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.MinecraftServer
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import ru.hollowhorizon.hollowengine.api.Local
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.api.VideoApi
import ru.hollowhorizon.hollowengine.api.VideoAudioPlacement
import ru.hollowhorizon.hollowengine.api.VideoPlayer
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.client.media.videoAudioPlacement
import ru.hollowhorizon.hollowengine.common.addons.HollowAddonsChangedEvent
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.events.factory.EventSubscription
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.sounds.MediaSource
import ru.hollowhorizon.hollowengine.common.textures.TextureContext
import ru.hollowhorizon.hollowengine.common.textures.TextureProvider
import ru.hollowhorizon.hollowengine.common.utils.isPhysicalClient
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang


/** A replicated playback command. An absent game tick means paused. */
@Serializable
@SchemaType
data class VideoPlayhead(
    val seconds: Double = 0.0,
    val startedAt: Long? = null,
    val speed: Float = 1f,
    val revision: Int = 0,
) {
    fun position(now: Long): Double =
        seconds + (startedAt?.let { (now - it).coerceAtLeast(0L) } ?: 0L) / 20.0 * speed
}

/** Owns one independent playback session. The renderer and UI borrow its current color texture. */
@Registerable
@AllowMultiple
@Syncable
@SerialName("hollowengine:video_player")
@EditorName(Lang.Hollowengine.Gui.VideoPlayer.TITLE)
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.EFFECTS)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.FILM_ID)
class VideoPlayerComponent(
    @EditorName(Lang.Hollowengine.Gui.VideoPlayer.SOURCE)
    @EditorAsset(".mp4", ".webm", ".mkv", ".mov", ".avi")
    @EditorNotAnimated
    var source: String = "",
    @EditorName(Lang.Hollowengine.Gui.VideoPlayer.AUTO_PLAY) @EditorNotAnimated var autoPlay: Boolean = true,
    @EditorName(Lang.Hollowengine.Gui.VideoPlayer.LOOP) @EditorNotAnimated var loop: Boolean = false,
    @EditorName(Lang.Hollowengine.Gui.VideoPlayer.VOLUME) @EditorRange(min = 0.0, max = 1.0, slider = true) var volume: Float = 1f,
    @EditorName(Lang.Hollowengine.Gui.VideoPlayer.SPEED) @EditorNotAnimated @EditorRange(min = 0.5, max = 2.0) var speed: Float = 1f,
    @EditorName(Lang.Hollowengine.Gui.VideoPlayer.SPATIAL) @EditorNotAnimated var spatialAudio: Boolean = false,
    @EditorName(Lang.Hollowengine.Gui.VideoPlayer.RANGE) @EditorRange(min = 0.0) var audioRange: Float = 16f,
) : Component(), TextureProvider, SharedTemplateComponent {
    @Transient
    @Syncable
    @EditorHidden
    @EditorNotAnimated
    var playhead: VideoPlayhead? = null
        private set

    @Local
    private var playback: SceneVideoPlayback? = null
    @Local
    private var serviceChanges: EventSubscription? = null
    @Local
    private var suspended: SuspendedPlayback? = null

    private class SuspendedPlayback(val source: String, val autoPlay: Boolean, val command: VideoPlayhead?)

    val clientPlayer: VideoPlayer? get() = playback?.player
    val playing: Boolean get() = clientPlayer?.playing ?: playhead?.let { it.startedAt != null } ?: autoPlay
    val positionSeconds: Double get() = clientPlayer?.positionSeconds ?: playhead?.position(now()) ?: 0.0
    private val rate: Float get() = if (speed.isFinite()) speed.coerceIn(0.5f, 2f) else 1f

    fun play() {
        if (clientPlayer?.ended == true) return restart()
        if (playhead?.startedAt != null) {
            clientPlayer?.play()
            return
        }
        request(playhead?.seconds ?: 0.0, true)
    }

    /** Force playback from the beginning, including clients that have reached EOF independently. */
    fun restart() = request(0.0, true)

    fun pause() = request(positionSeconds, false)

    fun stop() = request(0.0, false)

    fun seek(seconds: Double) {
        require(seconds.isFinite() && seconds >= 0.0) { "Video position must be finite and nonnegative" }
        val running = playhead?.let { it.startedAt != null } ?: autoPlay
        request(seconds, running)
    }

    private fun request(seconds: Double, running: Boolean) {
        // A repeated seek or restart in the same game tick must still reach a detached client clock.
        playhead = VideoPlayhead(seconds, if (running) now() else null, rate, (playhead?.revision ?: 0) + 1)
    }

    override fun texture(output: String, context: TextureContext): ResourceLocation? =
        if (output in textureOutputs) clientPlayer?.texture else null

    override fun textureSize(output: String): Pair<Int, Int>? {
        if (output !in textureOutputs) return null
        val player = clientPlayer ?: return null
        if (player.videoWidth <= 0 || player.videoHeight <= 0) return null
        return player.videoWidth to player.videoHeight
    }

    override fun onEnable() {
        val previous = suspended
        suspended = null
        if (playhead == null || previous != null && previous.command == playhead &&
            (previous.source != source || previous.autoPlay != autoPlay)) {
            playhead = initial()
        } else if (playhead?.speed != rate) {
            seek(positionSeconds)
        }
        if (isPhysicalClient && scene.context.side == LogicalSide.CLIENT) {
            val current = SceneVideoPlayback(VideoApi.find())
            playback = current
            serviceChanges = HollowAddonsChangedEvent.register {
                Minecraft.getInstance().execute {
                    if (playback === current && current.rebind(VideoApi.find())) updatePlayer()
                }
            }
            updatePlayer()
        }
    }

    override fun onChanged(paths: Set<SchemaPath>) {
        if (paths.none { it.rootField?.key == ::playhead.name }) {
            when {
                paths.any { it.rootField?.key == ::source.name || it.rootField?.key == ::autoPlay.name } ->
                    playhead = initial()
                playhead?.speed != rate && paths.any { it.rootField?.key == ::speed.name } -> seek(positionSeconds)
            }
        }
        updatePlayer()
    }

    override fun onDisable() {
        if (!owner.isRemoved && !scene.isClosed && owner.component(componentId) === this) {
            suspended = SuspendedPlayback(source, autoPlay, playhead)
        }
        serviceChanges?.close()
        serviceChanges = null
        playback?.close()
        playback = null
    }

    private fun updatePlayer() {
        playback?.apply(source, playhead ?: initial(), now(), loop, volume, if (spatialAudio) ::placement else null)
    }

    private fun placement(): VideoAudioPlacement = videoAudioPlacement(sceneObject, audioRange)

    private fun now(): Long {
        val host = ownerOrNull?.scene ?: return 0L
        host.extensionOrNull<Entity>()?.let { return it.level().gameTime }
        host.extensionOrNull<Level>()?.let { return it.gameTime }
        return when (host.context.side) {
            LogicalSide.SERVER -> host.extensionOrNull<MinecraftServer>()?.overworld()?.gameTime ?: 0L
            LogicalSide.CLIENT -> if (isPhysicalClient) Minecraft.getInstance()?.level?.gameTime ?: 0L else 0L
        }
    }

    private fun initial() = VideoPlayhead(startedAt = if (autoPlay) now() else null, speed = rate)

    companion object {
        val VideoExtensions = listOf(".mp4", ".webm", ".mkv", ".mov", ".avi")
        fun isVideoAsset(source: String) = VideoExtensions.any { source.endsWith(it, ignoreCase = true) }
    }
}

internal fun videoSource(value: String): MediaSource = when {
    value.startsWith("file:") || value.startsWith("resource:") || value.contains("://") -> MediaSource.parse(value)
    else -> ResourceLocation.tryParse(value)?.let(MediaSource::Resource) ?: MediaSource.File(value)
}
