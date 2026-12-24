package ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui

import androidx.compose.runtime.mutableFloatStateOf
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.*
import ru.hollowhorizon.hollowengine.common.utils.Color
import kotlin.test.*

class SegmentWaveTest {
    @Test
    fun `a late clip stays drawn at the same screen position across zoom levels`() {
        val clip = TimelineSegment("clip", 20.8f, 2.875f, "Sound", Color("61AFEF"))
        val wave = SegmentWaveform(floatArrayOf(1f, 0.25f), clip.length.toDouble(), null, 0f)
        val timeline = TimelineController().apply {
            workAreaEnd = 61f
            lanes += SegmentLane("audio", "Audio").apply {
                segments += clip
                waveform = { wave }
            }
        }
        HollowUiSurface().use { surface ->
            surface.setContent { HollowTimelineEditor(timeline, refresh = {}) }
            var clock = 0L
            fun frame() = surface.frame(854f, 300f, -1f, -1f, clock.also { clock += 16_000_000L })
            val viewport = frame().nodes.single { it.id == "timeline-lane-viewport" }
            val scroll = assertNotNull(viewport.scrollHandle())
            for (zoom in listOf(32f, 40.18777f, 100f, 32f)) {
                timeline.pixelsPerSecond = zoom
                frame()
                scroll.scrollTo(x = timeline.timeX(clip.start) - 100f)
                repeat(3) { frame() }
                val sample = frame()
                val columns = UiCommandRenderer().collect(sample.root, sample.layout).filterIsInstance<DrawBoxCommand>()
                    .filter { "timeline-waveform" in it.node.tags }
                assertEquals((clip.length * zoom).toInt() - 2, columns.size, "zoom $zoom")
                assertTrue(columns.first().rect.height > columns.last().rect.height)
            }
        }
    }

    @Test
    fun `scrolling inside a long clip preserves the sample offset and bounds drawing to the viewport`() {
        val clip = TimelineSegment("clip", 15f, 60f, "Sound", Color("61AFEF"))
        val wave = SegmentWaveform(floatArrayOf(0f, 1f), 60.0, null, 0f)
        val timeline = TimelineController()
        val zoom = 100f
        val start = mutableFloatStateOf(20f)
        HollowUiSurface().use { surface ->
            surface.setContent {
                val range = timeline.visibleTimeRange(timeline.timeX(start.floatValue, zoom), 300f, zoom)
                SegmentWave(wave, clip, clip.length * zoom, 28f, zoom, range, UiColor.White)
            }
            fun columns(time: Float): List<DrawBoxCommand> {
                start.floatValue = time
                val frame = surface.frame(6000f, 32f, -1f, -1f, (time * 1_000_000).toLong())
                return UiCommandRenderer().collect(frame.root, frame.layout).filterIsInstance<DrawBoxCommand>()
            }
            val quiet = columns(20f)
            val loud = columns(55f)
            assertTrue(loud.size in 300..(300 + 2 * TimelineCullMargin.toInt() + 2))
            assertTrue(loud.first().rect.height > quiet.first().rect.height)
            assertTrue(columns(80f).isEmpty())
        }
    }
}
