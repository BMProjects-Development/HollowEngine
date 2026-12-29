package ru.hollowhorizon.hollowengine.common.media

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.api.VideoPlaybackOptions
import ru.hollowhorizon.hollowengine.api.VideoPlayer

internal class TestVideoPlayer(
    override val source: String,
    options: VideoPlaybackOptions = VideoPlaybackOptions(),
) : VideoPlayer {
    val listeners = mutableSetOf<() -> Unit>()
    var closed = false
        private set
    override val texture: ResourceLocation? = null
    override val videoWidth = 0
    override val videoHeight = 0
    override var durationSeconds = 0.0
    override var positionSeconds = options.startSeconds
        private set
    override var playing = options.autoPlay
        private set
    override var ended = false
    override val error: Throwable? = null
    private var gain = options.volume
    override val volume get() = gain
    override var speed = options.speed

    override fun play() {
        playing = true
        ended = false
    }

    override fun pause() {
        playing = false
    }

    override fun seek(seconds: Double) {
        positionSeconds = seconds
        ended = false
    }

    override fun setVolume(volume: Float) {
        gain = volume
    }

    override fun addFrameListener(listener: () -> Unit): AutoCloseable {
        listeners.add(listener)
        return AutoCloseable { listeners.remove(listener) }
    }

    fun notifyFrame() = listeners.toList().forEach { it() }

    override fun close() {
        closed = true
        playing = false
    }
}
