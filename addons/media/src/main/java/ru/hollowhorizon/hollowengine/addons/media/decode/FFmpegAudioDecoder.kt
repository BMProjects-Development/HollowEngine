package ru.hollowhorizon.hollowengine.addons.media.decode

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Video timing adapter over the same decoder used for standalone sound playback. */
class FFmpegAudioDecoder(
    private val source: String,
    private val info: VideoStreamInfo,
    private val startSeconds: Double,
) {
    /** The receiver owns each chunk as soon as it is called, including cancellation during send. */
    suspend fun decode(send: suspend (AudioChunk) -> Unit) {
        if (!info.hasAudio) return
        FFmpegSoundStream(FFmpegMedia.openInput(source), startSeconds).use { stream ->
            val format = stream.format
            while (true) {
                currentCoroutineContext().ensureActive()
                val pcm = stream.read(16_384)
                if (!pcm.hasRemaining()) break
                val duration = pcm.remaining().toDouble() / (format.channels * 2 * format.sampleRate)
                val chunk = AudioChunk(pcm, format.sampleRate.toInt(), format.channels, stream.positionSeconds - duration, duration) {}
                send(chunk)
            }
        }
    }
}
