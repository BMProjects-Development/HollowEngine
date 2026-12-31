package ru.hollowhorizon.hollowengine.addons.media.playback

import kotlinx.coroutines.channels.Channel
import ru.hollowhorizon.hollowengine.addons.media.decode.MediaFrame

/** One decoder and one presentation clock. Only the producer suspends. */
internal class FrameChannel<T : MediaFrame>(capacity: Int) : AutoCloseable {
    private val frames = Channel<T>(capacity.coerceAtLeast(1) - 1, onUndeliveredElement = { it.close() })
    private var pending: T? = null

    suspend fun send(frame: T) = frames.send(frame)

    private fun peek(): T? = pending ?: frames.tryReceive().getOrNull()?.also { pending = it }

    /** The caller owns a returned frame. Cancellation may discard only frames still held here. */
    @Synchronized
    fun poll(until: Double = Double.POSITIVE_INFINITY): T? {
        val frame = peek() ?: return null
        if (frame.timestampSeconds > until) return null
        pending = null
        return frame
    }

    /** Checked after the decoder has finished, including the frame held for a later tick. */
    @Synchronized
    fun isDrained(): Boolean = peek() == null

    @Synchronized
    override fun close() {
        frames.cancel()
        pending?.close()
        pending = null
    }
}
