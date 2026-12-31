package ru.hollowhorizon.hollowengine.addons.media.decode

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.global.avcodec.*
import org.bytedeco.ffmpeg.global.avformat.*
import org.bytedeco.ffmpeg.global.avutil.*
import org.bytedeco.ffmpeg.global.swscale.*
import org.bytedeco.ffmpeg.swscale.SwsContext
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.DoublePointer
import java.nio.ByteBuffer

class FFmpegVideoFrameDecoder(
    private val source: String,
    private val info: VideoStreamInfo,
    private val startSeconds: Double,
    private val bufferPool: ByteBufferPool = ByteBufferPool(maxPooledBuffers = 32),
) {
    /** The receiver owns each frame as soon as it is called, including cancellation during send. */
    suspend fun decode(send: suspend (YuvVideoFrame) -> Unit) {
        val input = FFmpegMedia.openInput(source)
        val format = input.format
        var codec: AVCodecContext? = null
        var packet: AVPacket? = null
        var decoded: AVFrame? = null
        var preceding: AVFrame? = null
        var scaled: ScaledYuvFrame? = null

        try {
            packet = av_packet_alloc() ?: error("Failed to allocate FFmpeg video packet")
            decoded = av_frame_alloc() ?: error("Failed to allocate FFmpeg video frame")
            codec = FFmpegMedia.createCodec(format, info.videoStreamIndex, open = true)
            val stream = format.streams(info.videoStreamIndex)
            val timeBaseSeconds = av_q2d(stream.time_base())
            val streamStartTimestamp = FFmpegMedia.streamStartTimestamp(stream.start_time())
            val streamStartSeconds = streamStartTimestamp * timeBaseSeconds

            if (startSeconds > 0.0) {
                val seekTimestamp =
                    FFmpegMedia.secondsToStreamTimestamp(startSeconds, timeBaseSeconds, streamStartTimestamp)
                if (av_seek_frame(format, info.videoStreamIndex, seekTimestamp, AVSEEK_FLAG_BACKWARD) >= 0) {
                    avcodec_flush_buffers(codec)
                }
            }

            suspend fun publish(image: AVFrame) {
                if (scaled == null && !isDirectlyPackable(image)) {
                    scaled = ScaledYuvFrame(info.width, info.height)
                }
                val timestamp = FFmpegMedia.frameTimestampSeconds(image, timeBaseSeconds, streamStartSeconds)
                currentCoroutineContext().ensureActive()
                send(packFrame(image, scaled, timestamp))
            }

            suspend fun emitDecoded() {
                val timestamp = FFmpegMedia.frameTimestampSeconds(decoded, timeBaseSeconds, streamStartSeconds)
                if (timestamp + FrameTimestampToleranceSeconds < startSeconds) {
                    val held = preceding ?: checkNotNull(av_frame_alloc()).also { preceding = it }
                    av_frame_unref(held)
                    av_frame_move_ref(held, decoded)
                    return
                }
                preceding?.let { held ->
                    if (timestamp > startSeconds + FrameTimestampToleranceSeconds) publish(held)
                    av_frame_free(held)
                    preceding = null
                }
                publish(decoded)
            }

            while (true) {
                currentCoroutineContext().ensureActive()
                input.progress()
                if (av_read_frame(format, packet) < 0) break
                try {
                    if (packet.stream_index() == info.videoStreamIndex && avcodec_send_packet(codec, packet) == 0) {
                        while (avcodec_receive_frame(codec, decoded) == 0) emitDecoded()
                    }
                } finally {
                    av_packet_unref(packet)
                }
            }

            avcodec_send_packet(codec, null)
            while (avcodec_receive_frame(codec, decoded) == 0) emitDecoded()
            preceding?.let { publish(it) }
        } finally {
            scaled?.close()
            preceding?.let { av_frame_free(it) }
            decoded?.let { av_frame_free(it) }
            packet?.let { av_packet_free(it) }
            codec?.let { avcodec_free_context(it) }
            input.close()
        }
    }

    /** Whether the decoded frame's planes can be copied out as-is, without an sws conversion pass. */
    private fun isDirectlyPackable(decoded: AVFrame): Boolean {
        val directFormat = when (decoded.format()) {
            AV_PIX_FMT_YUV420P, AV_PIX_FMT_YUVJ420P, AV_PIX_FMT_NV12 -> true
            else -> false
        }
        if (!directFormat) return false
        val planes = if (decoded.format() == AV_PIX_FMT_NV12) 2 else 3
        for (plane in 0 until planes) {
            if (decoded.linesize(plane) <= 0) return false
        }
        return true
    }

    private fun packFrame(decoded: AVFrame, scaled: ScaledYuvFrame?, timestamp: Double): YuvVideoFrame {
        val width = info.width
        val height = info.height
        val chromaWidth = (width + 1) / 2
        val chromaHeight = (height + 1) / 2
        val sourceFrame: AVFrame
        val format: VideoPixelFormat
        if (scaled != null) {
            scaled.scale(decoded)
            sourceFrame = scaled.frame
            format = VideoPixelFormat.YUV420P
        } else {
            sourceFrame = decoded
            format = if (decoded.format() == AV_PIX_FMT_NV12) VideoPixelFormat.NV12 else VideoPixelFormat.YUV420P
        }

        val target = bufferPool.acquire(YuvVideoFrame.packedSize(width, height))
        try {
            putPlane(target, sourceFrame.data(0), sourceFrame.linesize(0), width, height)
            if (format == VideoPixelFormat.NV12) {
                putPlane(target, sourceFrame.data(1), sourceFrame.linesize(1), chromaWidth * 2, chromaHeight)
            } else {
                putPlane(target, sourceFrame.data(1), sourceFrame.linesize(1), chromaWidth, chromaHeight)
                putPlane(target, sourceFrame.data(2), sourceFrame.linesize(2), chromaWidth, chromaHeight)
            }
            target.flip()

            return YuvVideoFrame(
                data = target,
                format = format,
                width = width,
                height = height,
                timestampSeconds = timestamp,
                fullRange = decoded.color_range() == AVCOL_RANGE_JPEG || decoded.format() == AV_PIX_FMT_YUVJ420P,
                bt709 = isBt709(decoded),
                release = bufferPool::release,
            )
        } catch (error: Throwable) {
            bufferPool.release(target)
            throw error
        }
    }

    private fun isBt709(decoded: AVFrame): Boolean = when (decoded.colorspace()) {
        AVCOL_SPC_BT709 -> true
        AVCOL_SPC_BT470BG, AVCOL_SPC_SMPTE170M -> false
        // Unspecified: HD content is almost always BT.709, SD almost always BT.601.
        else -> info.height >= 720
    }

    private fun putPlane(target: ByteBuffer, plane: BytePointer, stride: Int, rowBytes: Int, rows: Int) {
        val source = BytePointer(plane).position(0).capacity(stride.toLong() * rows).asByteBuffer()
        if (stride == rowBytes) {
            source.limit(rowBytes * rows)
            target.put(source)
            return
        }
        var offset = 0
        repeat(rows) {
            source.limit(offset + rowBytes).position(offset)
            target.put(source)
            offset += stride
        }
    }

    /** An owned YUV420P frame plus the sws context that fills it, for sources in other pixel formats. */
    private inner class ScaledYuvFrame(width: Int, height: Int) : AutoCloseable {
        val frame: AVFrame = av_frame_alloc() ?: error("Failed to allocate FFmpeg YUV frame")
        private var scaler: SwsContext? = null
        private var scalerSourceFormat = Int.MIN_VALUE

        init {
            frame.format(AV_PIX_FMT_YUV420P).width(width).height(height)
            if (av_frame_get_buffer(frame, 0) < 0) {
                av_frame_free(frame)
                error("Failed to allocate FFmpeg YUV planes")
            }
        }

        fun scale(decoded: AVFrame) {
            val scaler = scalerFor(decoded.format())
            val rows = sws_scale(scaler, decoded.data(), decoded.linesize(), 0, info.height, frame.data(), frame.linesize())
            check(rows == info.height) { "Incomplete FFmpeg color conversion ($rows of ${info.height} rows)" }
        }

        private fun scalerFor(sourceFormat: Int): SwsContext {
            val existing = scaler
            if (existing != null && scalerSourceFormat == sourceFormat) return existing
            val created = sws_getContext(
                info.width,
                info.height,
                sourceFormat,
                info.width,
                info.height,
                AV_PIX_FMT_YUV420P,
                SWS_BILINEAR,
                null,
                null,
                null as DoublePointer?,
            ) ?: error("Failed to create FFmpeg YUV scaler")
            existing?.let { sws_freeContext(it) }
            scaler = created
            scalerSourceFormat = sourceFormat
            return created
        }

        override fun close() {
            scaler?.let { sws_freeContext(it) }
            av_frame_free(frame)
        }
    }
}

private const val FrameTimestampToleranceSeconds = 0.001
