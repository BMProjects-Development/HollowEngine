package ru.hollowhorizon.hollowengine.addons.media.capture

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import ru.hollowhorizon.hollowengine.api.ClipOptions
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*

class ClipRecorderTest {
    @Test
    fun `recording handles an odd size and removes scratch files`(@TempDir dir: Path) = runBlocking {
        assumeTrue(System.getenv("HOLLOW_TEST_FFMPEG") == "1")
        val audio = System.getenv("HOLLOW_TEST_PROCESS_AUDIO") == "1"
        val image = BufferedImage(321, 181, BufferedImage.TYPE_INT_RGB)
        val recorder = ClipRecorder(dir)
        val clip = recorder.record(ClipOptions(500, 10, audio)) { image }
        assertEquals(320, clip.width)
        assertEquals(180, clip.height)
        assertEquals(5, clip.frames)
        assertTrue(Files.size(clip.path) > 0)
        assertEquals(listOf(clip.path), Files.list(dir).use { it.toList() })
        var reads = 0
        assertFailsWith<IllegalStateException> {
            recorder.record(ClipOptions(500, 10, false)) {
                if (++reads == 2) error("stop capture")
                image
            }
        }
        assertEquals(listOf(clip.path), Files.list(dir).use { it.toList() })
    }
}
