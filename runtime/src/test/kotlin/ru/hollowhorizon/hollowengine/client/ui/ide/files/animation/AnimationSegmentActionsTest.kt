package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.HollowUiSurface
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimationDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.HollowTimelineEditor
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineKeys
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.playback.*
import kotlin.test.*

class AnimationSegmentActionsTest {
    private val source = AnimationAsset(
        duration = 5f,
        clips = listOf(AnimationClipPlacement(clip = "test:wave.anim", start = 1f, length = 1f)),
        events = listOf(TimelineEvent(1.5f, "wave"), TimelineEvent(4f, "end")),
    )
    private val doc = HollowIdeAnimationDocument(AnimationFormat.write(source))
    private val session = AnimationTimelineSession(doc) { null }.apply { sync() }
    private val timeline = session.timeline
    private val events = session.playback.eventLane

    private fun shortcut(key: Int) = assertTrue(TimelineKeys.handle(timeline, key, GLFW.GLFW_MOD_CONTROL))

    @Test
    fun `copy across lanes keeps offsets and renames copied markers`() {
        val clips = session.clips.rootLane
        timeline.selectSegment(clips, clips.segments.first())
        timeline.toggleSegmentSelection(events, events.segments.first())
        shortcut(GLFW.GLFW_KEY_C)
        timeline.applyCurrentTime(3f)
        shortcut(GLFW.GLFW_KEY_V)
        val pasted = doc.animation
        assertEquals(2, timeline.selectedSegments.size)
        assertEquals(3f, pasted.clips.last().start)
        assertEquals(3.5f, pasted.events.last().time)
        assertNotEquals("wave", pasted.events.last().name)
        assertTrue(doc.history.undo())
        assertEquals(source, doc.animation)
    }

    @Test
    fun `up and down visit events within the current filter`() {
        session.listing.activeScope = "playback"
        fun jump(key: Int, expected: Float) {
            assertTrue(TimelineKeys.handle(timeline, key, 0))
            assertEquals(expected, timeline.currentTime)
        }
        jump(GLFW.GLFW_KEY_UP, 1.5f)
        jump(GLFW.GLFW_KEY_UP, 4f)
        jump(GLFW.GLFW_KEY_DOWN, 1.5f)
    }

    @Test
    fun `cut paste duplicate and delete leave the adjacent event alone`() {
        timeline.selectSegment(events, events.segments.first())
        shortcut(GLFW.GLFW_KEY_X)
        assertEquals(listOf(source.events.last()), doc.animation.events)
        assertTrue(timeline.selectedSegments.isEmpty())
        timeline.applyCurrentTime(2.5f)
        shortcut(GLFW.GLFW_KEY_V)
        assertEquals(TimelineEvent(2.5f, "wave"), doc.animation.events.last())
        shortcut(GLFW.GLFW_KEY_D)
        assertTrue(doc.animation.events.last().time > 2.5f)
        assertTrue(TimelineKeys.handle(timeline, GLFW.GLFW_KEY_DELETE, 0))
        assertEquals(listOf(source.events.last(), TimelineEvent(2.5f, "wave")), doc.animation.events)
    }

    @Test
    fun `compact playback lanes accept shortcuts after a pointer selection`() {
        HollowUiSurface().use { surface ->
            surface.setContent {
                HollowTimelineEditor(timeline, refresh = {}, onKeyInput = { key, mods ->
                    TimelineKeys.handle(timeline, key, mods)
                })
            }
            var now = 0L
            fun frame() = surface.frame(1000f, 450f, -1f, -1f, now.also { now += 16_000_000L })
            frame()
            val first = frame()
            val marker = first.nodes.first { "timeline-marker" in it.tags }
            val key = first.layout[marker].rect
            assertTrue(key.width <= 12f)
            assertTrue("timeline-keyframe" in marker.tags)
            val x = key.x + key.width / 2f
            val y = key.y + key.height / 2f
            surface.runtime.mouseClicked(x, y, 0)
            surface.runtime.mouseReleased(x, y, 0)
            frame()
            assertTrue(surface.runtime.keyPressed(GLFW.GLFW_KEY_D, 0, GLFW.GLFW_MOD_CONTROL))
            assertEquals(3, doc.animation.events.size)
        }
    }
}
