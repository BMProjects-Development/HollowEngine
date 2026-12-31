package ru.hollowhorizon.hollowengine.client.sounds

import net.minecraft.client.sounds.AudioStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.sound.sampled.AudioFormat
import kotlin.math.roundToLong

/** Coordinates in seconds of decoded media, before playback pitch is applied. */
internal data class AudioRegion(val start: Double, val length: Double, val period: Double?) {
    init {
        require(start.isFinite() && start >= 0.0 && length.isFinite() && length > 0.0)
        require(period == null || period.isFinite() && period > 0.0)
    }
}

/** Limit and wrap in PCM frames, including a boundary falling inside a single OpenAL buffer. */
internal class AudioRegionStream(
    private val region: AudioRegion, cursor: Double, private val open: (Double) -> AudioStream,
) : AudioStream {
    private val elapsed = (cursor - region.start).coerceIn(0.0, region.length)
    private var stream = open(region.start + (region.period?.let { elapsed.mod(it) } ?: elapsed))
    private val format = stream.format
    private val frameSize = format.frameSize
    private val period = region.period?.let { frames(it).coerceAtLeast(1) }
    private var remaining = frames(region.length) - frames(elapsed)
    private var untilWrap = period?.let { it - frames(elapsed) % it } ?: remaining
    private var pending = ByteBuffer.allocate(0)
    private var closed = false

    private fun frames(seconds: Double) = (seconds * format.sampleRate).roundToLong()

    override fun getFormat(): AudioFormat = format

    @Synchronized
    override fun read(size: Int): ByteBuffer {
        require(size > 0)
        val result = ByteBuffer.allocateDirect(maxOf(1, size / frameSize) * frameSize).order(ByteOrder.LITTLE_ENDIAN)
        while (!closed && result.hasRemaining() && remaining > 0) {
            if (untilWrap == 0L) {
                val cycle = period ?: break
                stream.close()
                stream = open(region.start)
                require(format.matches(stream.format)) { "Audio format changed during a loop" }
                pending = ByteBuffer.allocate(0)
                untilWrap = cycle
            }
            if (!pending.hasRemaining()) {
                pending = stream.read(result.remaining())
                if (!pending.hasRemaining()) {
                    remaining = 0
                    break
                }
                check(pending.remaining() % frameSize == 0) { "Unaligned audio frame" }
            }
            val count = minOf(remaining, untilWrap, (minOf(pending.remaining(), result.remaining()) / frameSize).toLong())
            val bytes = count.toInt() * frameSize
            result.put(pending.slice().limit(bytes))
            pending.position(pending.position() + bytes)
            remaining -= count
            untilWrap -= count
        }
        return result.flip()
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        stream.close()
    }
}
