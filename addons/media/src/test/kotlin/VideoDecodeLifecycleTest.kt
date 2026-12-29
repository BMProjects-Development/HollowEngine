import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import net.minecraft.server.packs.resources.ResourceProvider
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.addons.media.decode.FFmpegInput
import ru.hollowhorizon.hollowengine.addons.media.decode.FFmpegMedia
import ru.hollowhorizon.hollowengine.addons.media.decode.FFmpegSoundStream
import ru.hollowhorizon.hollowengine.addons.media.decode.FFmpegVideoFrameDecoder
import ru.hollowhorizon.hollowengine.addons.media.playback.VideoPlaybackController
import ru.hollowhorizon.hollowengine.addons.media.playback.downmixStereo
import ru.hollowhorizon.hollowengine.api.VideoPlaybackOptions
import ru.hollowhorizon.hollowengine.common.sounds.MediaSource
import java.nio.file.Path
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class VideoDecodeLifecycleTest {
    private val source get() = Path.of(javaClass.getResource("/audio/video.mp4")!!.toURI()).toString()

    @Test
    fun `media reads video metadata and can seek an extracted audio track`() {
        val info = FFmpegMedia.readInfo(source)
        assertEquals(16, info.width)
        assertTrue(info.hasAudio)
        FFmpegSoundStream(FFmpegInput(MediaSource.File(source), ResourceProvider.EMPTY), 0.15).use {
            val chunk = it.read(1024)
            assertTrue(chunk.hasRemaining())
            assertTrue(it.positionSeconds >= 0.15)
        }
    }

    @Test
    fun `spatial audio downmix preserves signed samples without overflow`() {
        val pcm = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        pcm.asShortBuffer().put(shortArrayOf(32000, 30000, -32000, -30000, 11000, -11000))
        downmixStereo(pcm)
        assertEquals(6, pcm.remaining())
        assertEquals(listOf(31000, -31000, 0), List(3) { pcm.short.toInt() })
    }

    @Test
    fun `a paused seek between frames shows the image covering that time`() = runBlocking {
        val info = FFmpegMedia.readInfo(source)
        for ((target, expected) in listOf(0.15 to 0.1, 0.29 to 0.2, 0.3 to 0.2)) {
            val frames = mutableListOf<Double>()
            FFmpegVideoFrameDecoder(source, info, target).frames().collect { frame ->
                frame.use { frames.add(it.timestampSeconds) }
            }
            assertEquals(expected, frames.first(), 1e-5)
        }
    }

    @Test
    fun `a seek before metadata loads retains the requested preview frame`() = runBlocking {
        VideoPlaybackController(source, VideoPlaybackOptions(), this).use { controller ->
            controller.seekTo(0.1)
            controller.start()
            val ready = withTimeout(10_000) { controller.states.first { it.videoFinished || it.error != null } }
            assertEquals(null, ready.error)
            assertEquals(0.1, assertNotNull(controller.pollFrame(0.1)).timestampSeconds, 1e-5)
            assertEquals(0.2, assertNotNull(controller.pollFrame(0.2)).timestampSeconds, 1e-5)
        }
    }

    @Test
    fun `seeks and close cancel producers blocked on full queues`() = runBlocking {
        val parent = SupervisorJob()
        val scope = CoroutineScope(parent + Dispatchers.Default)
        val controller = VideoPlaybackController(
            source,
            VideoPlaybackOptions(maxQueuedVideoFrames = 1, maxQueuedAudioChunks = 1),
            scope
        )
        try {
            controller.start()
            withTimeout(10_000) { controller.states.first { it.info != null || it.error != null } }
            assertEquals(null, controller.state.error)
            delay(100)
            repeat(8) { controller.seekTo((it % 2) * 0.1); delay(10) }
            controller.close()
            withTimeout(5000) { parent.children.toList().forEach { it.join() } }
        } finally {
            controller.close(); parent.cancel()
        }
    }
}
