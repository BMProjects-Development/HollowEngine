package ru.hollowhorizon.hollowengine.client.sounds

import net.minecraft.client.Minecraft
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.client.sounds.ChannelAccess
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.sounds.SoundEmitterSpec
import ru.hollowhorizon.hollowengine.common.sounds.SoundPlayback
import ru.hollowhorizon.hollowengine.common.sounds.SoundSource
import java.util.*
import java.util.concurrent.Executor
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import net.minecraft.sounds.SoundSource as SoundCategory

/** All managed sounds are native Minecraft sound instances, including raw files and addon codecs. */
object ClientSounds {
    private val tokens = AtomicLong()
    private val sounds = LinkedHashMap<String, ManagedSound>()

    /** A sound to start again on the next tick, as one that goes to another moment of itself. */
    private class Replay(
        val source: SoundSource,
        val settings: SoundPlayback,
        val emitter: SoundEmitter,
        val start: Double,
        val timeoutSeconds: Float,
        val paused: Boolean,
        val pauseWithGame: Boolean,
        val onEnd: ((Boolean) -> Unit)?,
    )

    private val replays = LinkedHashMap<String, Replay>()
    private var lastFrame = 0L

    /** Whether Minecraft holds gameplay channels. UI playback may opt out of this pause. */
    private var engineHeld = false

    fun enginePaused(paused: Boolean) {
        engineHeld = paused
    }

    internal fun nextToken(): Long = tokens.incrementAndGet()

    /**
     * Plays [source] as [id]. A sound already playing as [id] with the same source takes the new settings and
     * emitter as it plays, unless they change how it is read; then, as any other, it starts over. [onEnd] is told,
     * once it is gone, whether it played through.
     */
    fun play(
        source: SoundSource,
        settings: SoundPlayback = SoundPlayback(),
        emitter: SoundEmitter = SoundEmitter { SoundEmitterState.Listener },
        id: String = UUID.randomUUID().toString(),
        timeoutSeconds: Float = DEFAULT_TIMEOUT,
        start: Double = 0.0,
        onEnd: ((playedThrough: Boolean) -> Unit)? = null,
    ): ManagedSound = play(source, settings, emitter, id, timeoutSeconds, start, pauseWithGame = true, onEnd = onEnd)

    /** [pauseWithGame] is false for UI previews, whose playback must continue under the pause menu. */
    fun play(
        source: SoundSource,
        settings: SoundPlayback = SoundPlayback(),
        emitter: SoundEmitter = SoundEmitter { SoundEmitterState.Listener },
        id: String = UUID.randomUUID().toString(),
        timeoutSeconds: Float = DEFAULT_TIMEOUT,
        start: Double = 0.0,
        pauseWithGame: Boolean,
        onEnd: ((playedThrough: Boolean) -> Unit)? = null,
    ): ManagedSound = playSource(source, settings, emitter, id, timeoutSeconds, start, pauseWithGame, onEnd)

    internal fun playSource(
        source: SoundSource, settings: SoundPlayback, emitter: SoundEmitter,
        id: String = UUID.randomUUID().toString(), timeoutSeconds: Float = DEFAULT_TIMEOUT,
        start: Double, pauseWithGame: Boolean, onEnd: ((Boolean) -> Unit)? = null, region: AudioRegion? = null,
        previewListeners: List<ListeningPoint>? = null,
    ): ManagedSound {
        check(Minecraft.getInstance().isSameThread) { "Play sounds on the client thread" }
        require(timeoutSeconds.isFinite() && timeoutSeconds >= 0f)
        replays.remove(id)
        sounds[id]?.let { playing ->
            if (start == 0.0 && playing.region == region && playing.reconfigure(source, settings, emitter)) {
                playing.previewListeners = previewListeners
                playing.configureGamePause(pauseWithGame, engineHeld)
                onEnd?.let { playing.onEnd = it }
                return playing
            }
        }
        sounds.remove(id)?.let { replaced ->
            replaced.onEnd = null
            replaced.close()
        }
        val sound = ManagedSound(id, source, settings, emitter, start.coerceAtLeast(0.0), region, pauseWithGame)
        sound.previewListeners = previewListeners
        sound.timeoutSeconds = timeoutSeconds
        sound.onEnd = onEnd
        sounds[id] = sound
        start(sound)
        return sound
    }

    fun play(
        source: SoundSource,
        settings: SoundPlayback,
        emitter: SoundEmitterSpec,
        id: String,
        onEnd: ((playedThrough: Boolean) -> Unit)? = null,
    ): ManagedSound = play(source, settings, emitter, id, pauseWithGame = true, onEnd = onEnd)

    fun play(
        source: SoundSource,
        settings: SoundPlayback,
        emitter: SoundEmitterSpec,
        id: String,
        pauseWithGame: Boolean,
        onEnd: ((playedThrough: Boolean) -> Unit)? = null,
    ): ManagedSound = play(source, settings, emitter.createEmitter(), id, emitter.timeoutSeconds(),
        pauseWithGame = pauseWithGame, onEnd = onEnd)

    fun find(id: String): ManagedSound? = sounds[id]

    fun stopMatching(location: ResourceLocation?, category: SoundCategory?) {
        sounds.values.filter { (location == null || it.location == location) && (category == null || it.source == category) }
            .forEach { stop(it.id, 0f) }
    }

    fun stop(id: String, fadeOut: Float? = null) {
        replays.remove(id)
        sounds[id]?.let { if (fadeOut == null) it.fadeOut() else it.fadeOut(fadeOut) }
    }

    /**
     * Takes [id] to [seconds] into itself. The stream cannot go back, so it starts over there on the next tick,
     * with everything else as it was.
     */
    fun seek(id: String, seconds: Double) {
        val playing = sounds[id] ?: return
        replays[id] = Replay(
            playing.input, playing.settings, playing.emitterNow(), seconds.coerceAtLeast(0.0), playing.timeoutSeconds,
            playing.isPaused, playing.pauseWithGame, playing.onEnd,
        )
        playing.onEnd = null
        playing.close()
    }

    private fun start(sound: ManagedSound) {
        if (!sound.updatesWhile(engineHeld)) return
        try {
            when (sound.refresh()) {
                SoundEmitterState.Listener, is SoundEmitterState.Available -> {
                    sound.started = true
                    Minecraft.getInstance().soundManager.play(sound)
                }
                else -> Unit
            }
        } catch (error: Exception) {
            sound.failure = error
            sound.close()
        }
    }

    /**
     * Called after SoundEngine.tick: native EOF, /stopsound and rejected plays release the same owner. It runs while
     * the game is paused, as it is under the IDE. Previews may start and seek then; gameplay sounds wait for the
     * sound engine to resume.
     */
    fun tick(paused: Boolean) {
        SoundAttachments.prune()
        val manager = Minecraft.getInstance().soundManager
        val iterator = sounds.values.iterator()
        while (iterator.hasNext()) {
            val sound = iterator.next()
            if (!sound.started && !sound.isStopped && sound.updatesWhile(engineHeld)) {
                if (!paused || !sound.pauseWithGame) sound.waitSeconds += SECONDS_PER_TICK
                start(sound)
                if (!sound.started && !sound.isStopped && sound.timeoutSeconds > 0f && sound.waitSeconds >= sound.timeoutSeconds) {
                    sound.failure = TimeoutException("Timed out waiting for the sound emitter")
                    sound.close()
                }
            }
            val ended = sound.started && (!manager.isActive(sound) || sound.channelStopped)
            if (sound.isStopped || ended) {
                val playedThrough = !sound.isStopped && sound.failure == null
                sound.failure?.let { HollowEngine.LOGGER.error("Sound '{}' failed", sound.id, it) }
                sound.close()
                iterator.remove()
                sound.onEnd?.let { report -> runCatching { report(playedThrough) } }
            }
        }
        val pending = replays.filterValues { !engineHeld || !it.pauseWithGame }
        pending.forEach { (id, replay) ->
            replays.remove(id)
            val sound = play(replay.source, replay.settings, replay.emitter, id, replay.timeoutSeconds, replay.start,
                replay.pauseWithGame, replay.onEnd)
            if (replay.paused) sound.pause()
        }
    }

    fun clear() {
        replays.clear()
        sounds.values.forEach { it.onEnd = null; it.close() }
        sounds.clear()
        SoundListener.reset()
        CameraAudio.reset()
        SoundEfx.reset()
    }

    /** Places every playing sound for this frame; the channels are Minecraft's, run on its sound [executor]. */
    fun frame(channels: Map<SoundInstance, ChannelAccess.ChannelHandle>, executor: Executor) {
        val now = System.nanoTime()
        val seconds = if (lastFrame == 0L) 0f else ((now - lastFrame) / NANOS_PER_SECOND).coerceIn(0f, MAX_FRAME)
        lastFrame = now
        if (!engineHeld) {
            SoundListener.update(seconds)
            CameraAudio.update(seconds)
        }
        channels.forEach { (instance, channel) ->
            if (instance is ManagedSound) {
                if (!instance.isStopped) instance.frame(channel, executor, seconds, engineHeld)
            } else if (!engineHeld) CameraAudio.apply(instance, channel)
        }
    }

    private fun SoundEmitterSpec.timeoutSeconds(): Float = when (this) {
        is SoundEmitterSpec.Attachment -> timeoutSeconds
        is SoundEmitterSpec.Rig -> timeoutSeconds
        is SoundEmitterSpec.Effect -> timeoutSeconds
        else -> DEFAULT_TIMEOUT
    }

    private const val DEFAULT_TIMEOUT = 5f
    private const val SECONDS_PER_TICK = 0.05f
    private const val NANOS_PER_SECOND = 1_000_000_000f

    /** The longest step a frame is taken as, so a hitch does not leap a sound's clock. */
    private const val MAX_FRAME = 0.25f
}
