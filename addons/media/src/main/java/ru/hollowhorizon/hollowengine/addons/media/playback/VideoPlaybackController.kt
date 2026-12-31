package ru.hollowhorizon.hollowengine.addons.media.playback

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import ru.hollowhorizon.hollowengine.addons.media.decode.*
import ru.hollowhorizon.hollowengine.api.VideoPlaybackOptions

class VideoPlaybackController(
    private val source: String,
    private val options: VideoPlaybackOptions,
    parentScope: CoroutineScope,
) : AutoCloseable {
    private val job = SupervisorJob(parentScope.coroutineContext[Job])
    private val scope = CoroutineScope(parentScope.coroutineContext + job + Dispatchers.IO)
    private val stateFlow = MutableStateFlow(VideoPlaybackState(source = source))
    private var pendingStart = options.startSeconds

    @Volatile
    private var tracks = Tracks(options)

    val states: StateFlow<VideoPlaybackState> = stateFlow.asStateFlow()
    val state: VideoPlaybackState get() = stateFlow.value
    internal val pendingAudio: FrameChannel<AudioChunk> get() = tracks.audio

    private val opening = scope.launch(start = CoroutineStart.LAZY) {
        try {
            val info = FFmpegMedia.readInfo(source)
            synchronized(this@VideoPlaybackController) {
                if (job.isActive) launchDecoders(info, pendingStart)
            }
        } catch (error: Throwable) {
            failUnlessCancelled(error, tracks)
        }
    }

    init {
        job.invokeOnCompletion { synchronized(this) { tracks.close() } }
    }

    fun start() {
        opening.start()
    }

    /** Consumers reset their playback clocks and OpenAL buffers to the same position. */
    @Synchronized
    fun seekTo(seconds: Double) {
        if (!job.isActive || state.status == VideoPlaybackStatus.FAILED) return
        pendingStart = seconds.coerceAtLeast(0.0)
        val info = state.info ?: return
        val previous = tracks
        tracks = Tracks(options)
        previous.close()
        launchDecoders(info, pendingStart)
    }

    /** The caller owns the returned frame until upload completes and must close it. */
    fun pollFrame(playbackSeconds: Double): YuvVideoFrame? {
        val current = tracks
        val until = playbackSeconds + FrameLeadToleranceSeconds
        val preview = state.status == VideoPlaybackStatus.BUFFERING
        var next = current.video.poll(if (preview) Double.POSITIVE_INFINITY else until) ?: return null
        while (true) {
            val newer = current.video.poll(until) ?: break
            next.close()
            next = newer
        }
        if (preview) publish(current) { copy(status = VideoPlaybackStatus.PLAYING) }
        return next
    }

    fun shouldFinish(audioDrained: Boolean): Boolean {
        val current = state
        if (current.status == VideoPlaybackStatus.FAILED) return true
        if (!current.videoFinished || !current.audioFinished) return false
        val playing = tracks
        return playing.video.isDrained() && playing.audio.isDrained() && (audioDrained || current.info?.hasAudio != true)
    }

    private fun launchDecoders(info: VideoStreamInfo, startSeconds: Double) {
        val target = tracks
        val start = if (info.durationSeconds > 0) minOf(startSeconds, info.durationSeconds) else startSeconds
        val running = scope.launch(start = CoroutineStart.LAZY) {
            try {
                coroutineScope {
                    launch {
                        FFmpegVideoFrameDecoder(source, info, start).decode(target.video::send)
                        publish(target) { copy(videoFinished = true) }
                    }
                    if (info.hasAudio) launch {
                        FFmpegAudioDecoder(source, info, start).decode(target.audio::send)
                        publish(target) { copy(audioFinished = true) }
                    }
                }
            } catch (error: Throwable) {
                failUnlessCancelled(error, target)
            }
        }
        target.producer = running
        stateFlow.value = VideoPlaybackState(source, info, VideoPlaybackStatus.BUFFERING, audioFinished = !info.hasAudio)
        running.start()
    }

    /** Check track identity and update the clock state under the same lock as seek. */
    @Synchronized
    private fun publish(target: Tracks, update: VideoPlaybackState.() -> VideoPlaybackState) {
        if (job.isActive && tracks === target && state.status != VideoPlaybackStatus.FAILED) {
            stateFlow.value = state.update()
        }
    }

    @Synchronized
    private fun failUnlessCancelled(error: Throwable, target: Tracks) {
        if (error is CancellationException || !job.isActive || target !== tracks) return
        stateFlow.value = state.copy(status = VideoPlaybackStatus.FAILED, error = error, videoFinished = true, audioFinished = true)
        target.close()
    }

    @Synchronized
    override fun close() {
        job.cancel()
        tracks.close()
    }

    private class Tracks(options: VideoPlaybackOptions) : AutoCloseable {
        val video = FrameChannel<YuvVideoFrame>(options.maxQueuedVideoFrames)
        val audio = FrameChannel<AudioChunk>(options.maxQueuedAudioChunks)
        var producer: Job? = null

        override fun close() {
            producer?.cancel()
            video.close()
            audio.close()
        }
    }
}

data class VideoPlaybackState(
    val source: String,
    val info: VideoStreamInfo? = null,
    val status: VideoPlaybackStatus = VideoPlaybackStatus.OPENING,
    val videoFinished: Boolean = false,
    val audioFinished: Boolean = false,
    val error: Throwable? = null,
)

enum class VideoPlaybackStatus {
    OPENING, BUFFERING, PLAYING, FAILED,
}

private const val FrameLeadToleranceSeconds = 0.015
