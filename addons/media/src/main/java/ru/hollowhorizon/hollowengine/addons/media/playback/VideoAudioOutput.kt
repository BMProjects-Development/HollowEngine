package ru.hollowhorizon.hollowengine.addons.media.playback

import org.lwjgl.openal.AL
import org.lwjgl.openal.AL10.*
import org.lwjgl.openal.AL11.AL_SEC_OFFSET
import org.lwjgl.openal.ALC10.alcGetCurrentContext
import org.lwjgl.openal.SOFTSourceSpatialize.AL_SOURCE_SPATIALIZE_SOFT
import ru.hollowhorizon.hollowengine.addons.media.decode.AudioChunk
import ru.hollowhorizon.hollowengine.api.VideoAudioPlacement
import java.nio.ByteBuffer
import java.util.*

class VideoAudioOutput(
    private val bufferCount: Int = 8,
    volume: Float = 1f,
    speed: Float = 1f,
    private val spatialAudio: (() -> VideoAudioPlacement)? = null,
) : AutoCloseable {
    private var source = 0
    private var context = 0L
    private var pitch = speed
    private var downmix = false
    private var gain = 1f
    private val buffers = IntArray(bufferCount)
    private val freeBuffers = ArrayDeque<Int>(bufferCount)
    private val queued = ArrayDeque<AudioBufferMeta>(bufferCount)
    private var lastClockSeconds = 0.0
    private var paused = false

    var volume: Float = volume.coerceIn(0f, 1f)
        private set

    /** A sound engine reload destroys the old context, including its sources and buffers. */
    private fun available(): Boolean {
        val active = runCatching { alcGetCurrentContext() }.getOrDefault(0L)
        if (active != context) {
            context = active
            source = 0
            freeBuffers.clear()
            queued.clear()
            buffers.fill(0)
        }
        return source != 0
    }

    private fun initialize() {
        if (available() || context == 0L) return
        source = alGenSources()
        if (source == 0) return
        alSourcef(source, AL_GAIN, volume * gain)
        alSourcef(source, AL_PITCH, pitch)
        alSourcei(source, AL_SOURCE_RELATIVE, AL_TRUE)
        alSourcef(source, AL_ROLLOFF_FACTOR, 0f)
        val supportsSpatial = AL.getCapabilities().AL_SOFT_source_spatialize
        if (supportsSpatial) {
            alSourcei(source, AL_SOURCE_SPATIALIZE_SOFT, if (spatialAudio != null) AL_TRUE else AL_FALSE)
        }
        downmix = !supportsSpatial && spatialAudio != null
        for (index in buffers.indices) {
            buffers[index] = alGenBuffers()
            freeBuffers.addLast(buffers[index])
        }
    }

    fun setVolume(value: Float) {
        volume = value.coerceIn(0f, 1f)
        if (available()) alSourcef(source, AL_GAIN, volume * gain)
    }

    fun setSpeed(speed: Float) {
        pitch = speed
        if (available()) alSourcef(source, AL_PITCH, speed)
    }

    fun pause() {
        paused = true
        if (available()) alSourcePause(source)
    }

    fun resume() {
        paused = false
        if (available() && queued.isNotEmpty() && alGetSourcei(source, AL_SOURCE_STATE) != AL_PLAYING) {
            alSourcePlay(source)
        }
    }

    /** Drops everything queued (for seeks); the clock restarts from the next queued chunk. */
    fun flush() {
        if (!available()) return
        alSourceStop(source)
        while (queued.isNotEmpty()) {
            freeBuffers.addLast(alSourceUnqueueBuffers(source))
            queued.removeFirst()
        }
        lastClockSeconds = 0.0
    }

    fun pump(chunks: Queue<AudioChunk>, positionSeconds: Double) {
        initialize()
        if (source == 0) {
            while (true) {
                val next = chunks.peek() ?: break
                if (next.timestampSeconds > positionSeconds) break
                chunks.poll()?.close()
            }
            return
        }
        spatialAudio?.invoke()?.let { placement ->
            val point = placement.direction
            alSource3f(source, AL_POSITION, point.x.toFloat(), point.y.toFloat(), point.z.toFloat())
            gain = placement.gain
            alSourcef(source, AL_GAIN, volume * gain)
        }
        recycleProcessedBuffers()
        while (freeBuffers.isNotEmpty()) {
            val chunk = chunks.poll() ?: break
            queue(chunk)
        }
        if (!paused && queued.isNotEmpty() && alGetSourcei(source, AL_SOURCE_STATE) != AL_PLAYING) {
            alSourcePlay(source)
        }
    }

    fun clockSeconds(fallbackSeconds: Double): Double {
        if (!available()) return fallbackSeconds
        recycleProcessedBuffers()
        val current = queued.firstOrNull() ?: return maxOf(fallbackSeconds, lastClockSeconds)
        val state = alGetSourcei(source, AL_SOURCE_STATE)
        val offset = if (state == AL_PLAYING) alGetSourcef(source, AL_SEC_OFFSET).toDouble() else 0.0
        lastClockSeconds = current.startSeconds + offset
        return lastClockSeconds
    }

    fun isDrained(): Boolean {
        if (!available()) return true
        recycleProcessedBuffers()
        return queued.isEmpty()
    }

    private fun queue(chunk: AudioChunk) {
        val buffer = freeBuffers.removeFirst()
        val format = when (chunk.channels) {
            1 -> AL_FORMAT_MONO16
            2 -> if (downmix) AL_FORMAT_MONO16 else AL_FORMAT_STEREO16
            else -> {
                freeBuffers.addLast(buffer)
                chunk.close()
                error("Unsupported OpenAL channel count: ${chunk.channels}")
            }
        }
        chunk.pcm.position(0)
        if (downmix && chunk.channels == 2) downmixStereo(chunk.pcm)
        alBufferData(buffer, format, chunk.pcm, chunk.sampleRate)
        alSourceQueueBuffers(source, buffer)
        queued.addLast(AudioBufferMeta(buffer, chunk.timestampSeconds, chunk.durationSeconds))
        chunk.close()
    }

    private fun recycleProcessedBuffers() {
        if (source == 0) return
        val processed = alGetSourcei(source, AL_BUFFERS_PROCESSED)
        repeat(processed) {
            val buffer = alSourceUnqueueBuffers(source)
            val meta = if (queued.isEmpty()) null else queued.removeFirst()
            if (meta != null) lastClockSeconds = meta.startSeconds + meta.durationSeconds
            freeBuffers.addLast(buffer)
        }
        if (!paused && queued.isNotEmpty() && alGetSourcei(source, AL_SOURCE_STATE) == AL_STOPPED) {
            alSourcePlay(source)
        }
    }

    override fun close() {
        if (available()) {
            alSourceStop(source)
            while (queued.isNotEmpty()) {
                freeBuffers.addLast(alSourceUnqueueBuffers(source))
                queued.removeFirst()
            }
            alDeleteSources(source)
            source = 0
        }
        if (buffers.any { it != 0 }) {
            alDeleteBuffers(buffers)
        }
    }

    private data class AudioBufferMeta(
        val buffer: Int,
        val startSeconds: Double,
        val durationSeconds: Double,
    )
}

/** AudioChunk PCM is signed 16-bit. Compress in place after the decoder transfers ownership. */
internal fun downmixStereo(pcm: ByteBuffer) {
    val samples = pcm.asShortBuffer()
    val frames = samples.remaining() / 2
    repeat(frames) { i ->
        samples.put(i, ((samples[i * 2] + samples[i * 2 + 1]) / 2).toShort())
    }
    pcm.limit(pcm.position() + frames * Short.SIZE_BYTES)
}
