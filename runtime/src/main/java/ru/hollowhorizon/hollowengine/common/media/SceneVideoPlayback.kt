package ru.hollowhorizon.hollowengine.common.media

import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.api.VideoApi
import ru.hollowhorizon.hollowengine.api.VideoAudioPlacement
import ru.hollowhorizon.hollowengine.api.VideoPlaybackOptions
import ru.hollowhorizon.hollowengine.api.VideoPlayer

/** Client session attached to one logical player, independently of visible consumers. */
internal class SceneVideoPlayback(private var api: VideoApi?) : AutoCloseable {
    private var source: String? = null
    private var playhead: VideoPlayhead? = null
    private var loop = false
    private var spatial = false
    private var pendingPosition: Double? = null
    private var subscription: AutoCloseable? = null
    var player: VideoPlayer? = null
        private set

    fun rebind(next: VideoApi?): Boolean {
        if (next === api) return false
        close()
        api = next
        return true
    }

    fun apply(
        value: String, command: VideoPlayhead, now: Long, repeat: Boolean, volume: Float,
        placement: (() -> VideoAudioPlacement)? = null,
    ) {
        val gain = if (volume.isFinite()) volume.coerceIn(0f, 1f) else 0f
        val running = command.startedAt != null
        if (source != value || spatial != (placement != null)) {
            val start = if (source == value && playhead == command) player?.positionSeconds else null
            close()
            source = value
            spatial = placement != null
            if (value.isBlank()) return
            val options = VideoPlaybackOptions(
                closeOnEnd = false, autoPlay = running, startSeconds = start ?: command.position(now), volume = gain,
                speed = command.speed, pauseWithGame = true, spatialAudio = placement,
            )
            val created = runCatching { api?.createPlayer(videoSource(value), options) }
                .onFailure { HollowEngine.LOGGER.warn("Could not open video '{}'", value, it) }
                .getOrNull() ?: return
            player = created
            playhead = command
            pendingPosition = options.startSeconds
            subscription = created.addFrameListener { onFrame(created) }
        }
        val current = player ?: return
        loop = repeat
        if (current.volume != gain) current.setVolume(gain)
        if (playhead == command) return
        val previous = playhead
        playhead = command
        if (current.speed != command.speed) {
            current.speed = command.speed
            if (previous != null && previous.position(now) == command.position(now) &&
                running == (previous.startedAt != null)) return
        }
        val target = command.position(now)
        val duration = current.durationSeconds
        pendingPosition = if (duration > 0) null else target
        val offset = when {
            duration <= 0 -> target
            repeat -> target % duration
            else -> minOf(target, duration)
        }
        if (current.ended && duration > 0 && offset == duration) return
        if (!running) current.pause()
        if (current.positionSeconds != offset) current.seek(offset)
        if (running) current.play()
    }

    private fun onFrame(current: VideoPlayer) {
        if (current !== player || current.error != null) return
        val requested = pendingPosition
        if (requested != null && current.durationSeconds > 0) {
            pendingPosition = null
            if (loop && requested >= current.durationSeconds) current.seek(requested % current.durationSeconds)
        }
        if (loop && current.ended && playhead?.startedAt != null) current.play()
    }

    override fun close() {
        subscription?.close()
        subscription = null
        player?.close()
        player = null
        playhead = null
        pendingPosition = null
        source = null
    }
}
