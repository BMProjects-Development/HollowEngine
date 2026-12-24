package ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui

import ru.hollowhorizon.hollowengine.client.ui.HollowUiSurface
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.*
import ru.hollowhorizon.hollowengine.common.utils.Color
import kotlin.test.*

class TimelineSummaryTest {
    private val timeline = TimelineController()

    @Test
    fun `a filtered path keeps its identity and drops a redundant field name`() {
        val path = listOf("Screen / Picture / A", "Opacity")
        val opacity = timeline.addProperty(path, AnimProperty("alpha", "opacity", FloatPropertyType(), 1f))
        timeline.addProperty(path, AnimProperty("enabled", "Enabled", FloatPropertyType(), 1f))
        val expanded = timelineRows(timeline)
        assertEquals(listOf("Screen / Picture / A / Opacity", "opacity", "Enabled"), expanded.map { it.label })
        timeline.group(path.take(1)).isSelected = true
        timeline.trackSearchQuery = "picture opacity"
        timeline.onlyKeyed = true
        opacity.curves.single().keyframes.add(Keyframe(0f, 1f))
        val row = timelineRows(timeline).single()
        assertTrue(row.selected)
        assertEquals(expanded[1].id, row.id)
        assertSame(opacity, row.property)
        assertEquals("Screen / Picture / A / Opacity", row.label)
        timeline.onlyKeyed = false
        timeline.trackSearchQuery = "enabled"
        assertEquals("Screen / Picture / A / Opacity / Enabled", timelineRows(timeline).single().label)
    }

    @Test
    fun `a long path scrolls independently of the lock and fits again when widened`() {
        val path = listOf("Screen / Observatory / Signal 0", "Opacity")
        val track = timeline.addProperty(path, AnimProperty("amount", "Animated intensity", FloatPropertyType(), 0f))
        val row = timelineRows(timeline).single()
        timeline.headerWidth = TimelineMinHeaderWidth
        HollowUiSurface().use { surface ->
            surface.setContent { HollowTimelineEditor(timeline, refresh = {}) }
            var clock = 0L
            fun frame() = surface.frame(900f, 400f, -1f, -1f, clock.also { clock += 16_000_000L })
            fun lock() = frame().let { f -> f.layout[f.nodes.single { it.id == "${row.id}-lock" }].rect }
            frame()
            val rect = lock()
            val y = rect.y + rect.height / 2f
            val x = rect.x + rect.width / 2f
            assertTrue(x < TimelineMinHeaderWidth)
            surface.runtime.mouseScrolled(60f, y, 4f, 0f, GLFW.GLFW_MOD_SHIFT)
            assertEquals(rect, lock())
            surface.runtime.mouseClicked(x, y, 0)
            surface.runtime.mouseReleased(x, y, 0)
            assertTrue(track.isLocked)
            timeline.headerWidth = TimelineMaxHeaderWidth
            frame()
            val full = frame()
            val names = full.nodes.filter { "timeline-row-label" in it.tags }.map { full.layout[it].rect }
            assertTrue(names.first().x >= 0f)
            assertTrue(names.last().x + names.last().width < lock().x)
        }
    }

    @Test
    fun `events stay on one row and a repeated click reaches coinciding markers`() {
        val lane = SegmentLane("events", "Events", markers = true)
        val events = listOf(1f, 1f, 1.03f).mapIndexed { i, t -> TimelineSegment("event$i", t, 0f, "event$i", Color("E06C75")) }
        lane.segments.addAll(events)
        timeline.lanes += lane
        timeline.pixelsPerSecond = 100f
        assertEquals(TimelinePropertyRowHeight, timelineRows(timeline).single().height)
        HollowUiSurface().use { surface ->
            surface.setContent { HollowTimelineEditor(timeline, refresh = {}) }
            var clock = 0L
            fun frame() = surface.frame(900f, 400f, -1f, -1f, clock.also { clock += 16_000_000L })
            fun pick(x: Float, y: Float): TimelineSegment {
                surface.runtime.mouseClicked(x, y, 0)
                frame()
                surface.runtime.mouseReleased(x, y, 0)
                frame()
                return timeline.selectedSegments.single().segment
            }
            frame()
            val active = frame()
            val origin = active.layout[active.nodes.single { it.id == LaneContentId }].rect
            val x = origin.x + timeline.timeX(1f)
            val y = origin.y + TimelinePropertyRowHeight / 2f
            assertEquals(events.take(2).toSet(), setOf(pick(x, y), pick(x, y)))
            assertSame(events.last(), pick(x + 3f, y))
        }
    }

    @Test
    fun `dragging a folded summary moves its unlocked keys together and undo restores them`() {
        val path = listOf("Camera")
        val properties = listOf("Tilt", "Pan", "Roll").map { name ->
            timeline.addProperty(path, AnimProperty(name, name, FloatPropertyType(), 0f)).apply {
                curves.single().keyframes.add(Keyframe(1f, 0f))
            }
        }
        properties.last().isLocked = true
        timeline.group(path).isCollapsed = true
        timeline.pixelsPerSecond = 100f
        fun times() = properties.map { it.keyframes.single().time }
        HollowUiSurface().use { surface ->
            surface.setContent { HollowTimelineEditor(timeline, refresh = {}) }
            surface.frame(900f, 400f, -1f, -1f, 0L)
            val frame = surface.frame(900f, 400f, -1f, -1f, 16_000_000L)
            val marker = frame.nodes.single { "timeline-summary-key" in it.tags }
            val rect = frame.layout[marker].rect
            val x = rect.x + rect.width * 0.5f
            val y = rect.y + rect.height * 0.5f
            surface.runtime.mouseClicked(x, y, 0)
            assertEquals(2, timeline.selectedKeyframes.size)
            surface.runtime.mouseDragged(x + 100f, y, 0, 100f, 0f, 0)
            surface.frame(900f, 400f, x + 100f, y, 32_000_000L)
            surface.runtime.mouseReleased(x + 100f, y, 0)
            assertNull(timeline.dragDriver)
            assertEquals(listOf(2f, 2f, 1f), times())
            timeline.history.undo()
            assertEquals(listOf(1f, 1f, 1f), times())
        }
    }
}
