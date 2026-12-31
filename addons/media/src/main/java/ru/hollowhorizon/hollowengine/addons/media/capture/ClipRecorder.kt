package ru.hollowhorizon.hollowengine.addons.media.capture

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import ru.hollowhorizon.hollowengine.api.ClipRecorderApi
import ru.hollowhorizon.hollowengine.api.ClipOptions
import ru.hollowhorizon.hollowengine.api.RecordedClip
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.awt.image.DataBufferByte
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

internal class ClipRecorder(
    private val directory: Path = DirectoryManager.HOLLOW_ENGINE.resolve("exports").resolve("captures"),
) : ClipRecorderApi {
    private val busy = Mutex()

    override suspend fun record(options: ClipOptions, nextFrame: suspend () -> BufferedImage?): RecordedClip {
        check(busy.tryLock()) { "A recording is already in progress" }
        try {
            return withContext(Dispatchers.IO) {
                val encoder = ffmpeg()
                val first = requireNotNull(nextFrame()) { "No frames supplied" }
                val width = first.width.coerceAtLeast(2) and -2
                val height = first.height.coerceAtLeast(2) and -2
                require(width <= 3840 && height <= 2160) { "Capture is too large" }
                Files.createDirectories(directory)
                val video = Files.createTempFile(directory, "clip-", ".mp4")
                val audio = if (options.audio) video.resolveSibling("${video.fileName}.pcm") else null
                val result = if (audio == null) video else video.resolveSibling("${video.fileName}.mux.mp4")
                val log = video.resolveSibling("${video.fileName}.log")
                try {
                    val count = (options.durationMillis * options.fps / 1000.0).roundToInt().coerceAtLeast(1)
                    val stats = encode(encoder, width, height, options.fps, count, video, audio, log, first, nextFrame)
                    if (audio != null) {
                        runEncoder(encoder, log, listOf("-i", video.toString(), "-f", "s16le", "-ar",
                            ProcessAudio.RATE.toString(), "-ac", "2", "-i", audio.toString(),
                            "-c:v", "copy", "-c:a", "aac", "-af", "apad", "-shortest", result.toString())) {}
                        Files.move(result, video, REPLACE_EXISTING)
                    }
                    RecordedClip(video, width, height, stats.written, stats.captured, audio != null)
                } catch (failure: Throwable) {
                    Files.deleteIfExists(video)
                    if (result != video) Files.deleteIfExists(result)
                    throw failure
                } finally {
                    if (audio != null) Files.deleteIfExists(audio)
                    Files.deleteIfExists(log)
                }
            }
        } finally {
            busy.unlock()
        }
    }

    private data class FrameCount(val written: Int, val captured: Int)

    private suspend fun encode(
        encoder: String, width: Int, height: Int, fps: Int, frames: Int,
        video: Path, audio: Path?, log: Path, first: BufferedImage, nextFrame: suspend () -> BufferedImage?,
    ): FrameCount {
        val raster = BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR)
        val buffer = (raster.raster.dataBuffer as DataBufferByte).data
        var written = 0
        var captured = 0
        val args = listOf("-f", "rawvideo", "-pixel_format", "bgr24", "-video_size", "${width}x$height",
            "-framerate", fps.toString(), "-i", "pipe:0", "-an", "-c:v", "libx264", "-preset", "veryfast",
            "-crf", "18", "-pix_fmt", "yuv420p", "-movflags", "+faststart", video.toString())
        runEncoder(encoder, log, args) { process ->
            process.outputStream.buffered().use { out ->
                suspend fun capture(start: Long) {
                    fun elapsed() = (System.nanoTime() - start) / 1e9
                    fun write() {
                        out.write(buffer)
                        written++
                    }
                    while (written < frames) {
                        currentCoroutineContext().ensureActive()
                        val remaining = written.toDouble() / fps - elapsed()
                        if (remaining > 0) delay((remaining * 1000).toLong())
                        val image = if (written == 0) first else nextFrame() ?: break
                        val slot = (elapsed() * fps).roundToInt().coerceAtMost(frames - 1)
                        if (written != 0) while (written < slot) write()
                        val graphics = raster.createGraphics()
                        try {
                            val scale = minOf(width.toDouble() / image.width, height.toDouble() / image.height)
                            val w = (image.width * scale).roundToInt()
                            val h = (image.height * scale).roundToInt()
                            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                            graphics.color = Color.BLACK
                            graphics.fillRect(0, 0, width, height)
                            graphics.drawImage(image, (width - w) / 2, (height - h) / 2, w, h, null)
                        } finally {
                            graphics.dispose()
                        }
                        write()
                        captured++
                    }
                    delay(((written.toDouble() / fps - elapsed()) * 1000).toLong().coerceAtLeast(0))
                }
                if (audio == null) capture(System.nanoTime()) else ProcessAudio.record(audio, ::capture)
            }
        }
        return FrameCount(written, captured)
    }

    private suspend fun runEncoder(executable: String, log: Path, args: List<String>, input: suspend (Process) -> Unit) {
        val process = ProcessBuilder(listOf(executable, "-hide_banner", "-loglevel", "error", "-y") + args)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(log.toFile()).start()
        try {
            input(process)
            check(runInterruptible { process.waitFor(2, TimeUnit.MINUTES) }) { "FFmpeg timed out" }
            check(process.exitValue() == 0) { "FFmpeg: ${Files.readString(log).take(1000)}" }
        } finally {
            if (process.isAlive) process.destroyForcibly().waitFor()
        }
    }

    private fun ffmpeg(): String {
        val name = if (File.separatorChar == '\\') "ffmpeg.exe" else "ffmpeg"
        return System.getenv("PATH").orEmpty().split(File.pathSeparatorChar).asSequence()
            .map { File(it, name) }.firstOrNull { it.isAbsolute && it.isFile && it.canExecute() }?.absolutePath
            ?: error("Install FFmpeg with libx264 on PATH to record clips")
    }
}
