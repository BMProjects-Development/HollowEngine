package ru.hollowhorizon.hollowengine.addons.media.playback

import kotlinx.coroutines.CoroutineScope
import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.addons.media.events.VideoPlaybackEvent
import ru.hollowhorizon.hollowengine.api.VideoPlaybackOptions
import ru.hollowhorizon.hollowengine.api.VideoPlayer
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Decoding, audio and GPU presentation share one clock. The media addon calls [renderTick] on the render thread.
 */
class VideoPlayerSession(
    override val source: String,
    options: VideoPlaybackOptions,
    parentScope: CoroutineScope,
    private val onClosed: (VideoPlayerSession) -> Unit = {},
) : VideoPlayer {
    private val controller = VideoPlaybackController(source, options, parentScope)
    private val audioOutput = VideoAudioOutput(volume = options.volume, speed = options.speed, spatialAudio = options.spatialAudio)
    private val pauseWithGame = options.pauseWithGame
    private val surface = VideoSurfaceTexture()

    private var started = false
    private var closed = false
    private var userPaused = !options.autoPlay
    private var paused = userPaused
    private var endedInternal = false
    private var failurePosted = false
    private var seekPreviewPending = false
    // Composition can subscribe or dispose an observer while the render thread is notifying others.
    private val frameListeners = CopyOnWriteArrayList<() -> Unit>()

    private var clockBase = options.startSeconds
    private var clockMarkNanos = 0L

    private var monotonicFloorSeconds = options.startSeconds

    override val texture: ResourceLocation? get() = if (surface.ready) surface.location else null
    override val videoWidth: Int get() = controller.state.info?.width ?: 0
    override val videoHeight: Int get() = controller.state.info?.height ?: 0
    override val durationSeconds: Double get() = controller.state.info?.durationSeconds ?: 0.0
    override val positionSeconds: Double get() = playbackSeconds()
    override val playing: Boolean get() = started && !closed && !paused && !endedInternal && error == null
    override val ended: Boolean get() = endedInternal
    override val error: Throwable? get() = controller.state.error
    override val volume: Float get() = audioOutput.volume
    override var speed: Float = options.speed
        set(value) {
            if (closed || value == field) return
            require(value.isFinite() && value > 0f)
            clockBase = playbackSeconds()
            if (clockMarkNanos != 0L) clockMarkNanos = System.nanoTime()
            field = value
            audioOutput.setSpeed(value)
        }

    /** Runs one playback step on the render thread. Returns false once the session is closed. */
    fun renderTick(): Boolean {
        if (closed) return false
        if (!started) {
            started = true
            controller.start()
            VideoPlaybackEvent.Started.post(VideoPlaybackEvent.Started(source))
        }

        val state = controller.state
        state.error?.let { error ->
            postFailure(error)
            frameListeners.forEach { it() }
            return true
        }

        if (pauseWithGame) updatePause()
        if (!paused) {
            val seconds = playbackSeconds()
            if (state.info?.hasAudio == true) audioOutput.pump(controller.pendingAudio, seconds)
            val frame = controller.pollFrame(seconds)
            if (frame != null) {
                if (clockMarkNanos == 0L) clockMarkNanos = System.nanoTime()
                surface.upload(frame)
            }
            // A silent clip's last frame still occupies the rest of the media duration.
            if (!endedInternal && seconds >= durationSeconds && controller.shouldFinish(audioOutput.isDrained())) {
                clockBase = durationSeconds.takeIf { it > 0.0 } ?: seconds
                clockMarkNanos = 0L
                endedInternal = true
                VideoPlaybackEvent.Finished.post(VideoPlaybackEvent.Finished(source))
            }
        } else if (seekPreviewPending || !surface.ready) {
            controller.pollFrame(clockBase)?.let { frame ->
                seekPreviewPending = false
                surface.upload(frame)
            }
        }

        frameListeners.forEach { it() }
        return true
    }

    override fun play() {
        if (closed) return
        if (endedInternal) seek(0.0)
        userPaused = false
        updatePause()
    }

    override fun pause() {
        if (closed) return
        userPaused = true
        updatePause()
    }

    private fun updatePause() {
        val next = userPaused || pauseWithGame && Minecraft.getInstance().isPaused
        if (paused == next) return
        if (next) {
            clockBase = playbackSeconds()
            clockMarkNanos = 0L
            audioOutput.pause()
        } else {
            clockMarkNanos = if (surface.ready) System.nanoTime() else 0L
            audioOutput.resume()
        }
        paused = next
    }

    override fun seek(seconds: Double) {
        if (closed) return
        val duration = durationSeconds
        val target = seconds.coerceAtLeast(0.0).let { if (duration > 0.0) it.coerceAtMost(duration) else it }
        controller.seekTo(target)
        audioOutput.flush()
        clockBase = target
        clockMarkNanos = 0L
        monotonicFloorSeconds = target
        endedInternal = false
        seekPreviewPending = paused
    }

    override fun setVolume(volume: Float) {
        audioOutput.setVolume(volume)
    }

    override fun addFrameListener(listener: () -> Unit): AutoCloseable {
        frameListeners += listener
        return AutoCloseable { frameListeners.remove(listener) }
    }

    override fun close() {
        if (closed) return
        closed = true
        frameListeners.clear()
        controller.close()
        audioOutput.close()
        surface.close()
        controller.state.error?.let(::postFailure)
        onClosed(this)
    }

    private fun playbackSeconds(): Double {
        if (paused || endedInternal) return clockBase
        val fallback = if (clockMarkNanos == 0L) {
            clockBase
        } else {
            clockBase + (System.nanoTime() - clockMarkNanos) / NanosPerSecond * speed
        }
        val clock = if (controller.state.info?.hasAudio == true) audioOutput.clockSeconds(fallback) else fallback
        if (clock > monotonicFloorSeconds) monotonicFloorSeconds = clock
        return monotonicFloorSeconds
    }

    private fun postFailure(error: Throwable) {
        if (failurePosted) return
        failurePosted = true
        audioOutput.pause()
        audioOutput.flush()
        controller.close()
        HollowEngine.LOGGER.error("Video playback failed for '{}'", source, error)
        VideoPlaybackEvent.Failed.post(VideoPlaybackEvent.Failed(source, error))
    }
}

private const val NanosPerSecond = 1_000_000_000.0
