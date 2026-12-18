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
        sections = listOf(PlaybackSection("intro", start = 1f, end = 2f, after = listOf(
            PlaybackRule(action = PlaybackAction.JUMP, event = "wave"),
            PlaybackRule(action = PlaybackAction.JUMP, event = "end"),
        )), PlaybackSection("middle", start = 2f, end = 3f)),
    )
    private val doc = HollowIdeAnimationDocument(AnimationFormat.write(source))
    private val session = AnimationTimelineSession(doc) { null }.apply { sync() }
    private val timeline = session.timeline
    private val events = session.playback.eventLane
    private val sections = session.playback.sectionLane

    private fun shortcut(key: Int) = assertTrue(TimelineKeys.handle(timeline, key, GLFW.GLFW_MOD_CONTROL))

    @Test
    fun `copy across lanes keeps offsets and retargets only copied jump destinations`() {
        val clips = session.clips.rootLane
        timeline.selectSegment(clips, clips.segments.first())
        timeline.toggleSegmentSelection(events, events.segments.first())
        timeline.toggleSegmentSelection(sections, sections.segments.first())
        shortcut(GLFW.GLFW_KEY_C)
        timeline.applyCurrentTime(1f)
        shortcut(GLFW.GLFW_KEY_V)
        val pasted = doc.animation
        assertEquals(3, timeline.selectedSegments.size)
        assertEquals(3f, pasted.clips.last().start)
        assertEquals(3f, pasted.sections.last().start)
        assertEquals(3.5f, pasted.events.last().time)
        assertNotEquals("wave", pasted.events.last().name)
        assertEquals(listOf(pasted.events.last().name, "end"), pasted.sections.last().after.map { it.event })
        assertTrue(doc.history.undo())
        assertEquals(source, doc.animation)
    }

    @Test
    fun `up and down visit events and section edges within the current filter`() {
        session.listing.activeScope = "playback"
        fun jump(key: Int, expected: Float) {
            assertTrue(TimelineKeys.handle(timeline, key, 0))
            assertEquals(expected, timeline.currentTime)
        }
        jump(GLFW.GLFW_KEY_UP, 1f)
        jump(GLFW.GLFW_KEY_UP, 1.5f)
        jump(GLFW.GLFW_KEY_UP, 2f)
        jump(GLFW.GLFW_KEY_DOWN, 1.5f)
        events.isListed = false
        jump(GLFW.GLFW_KEY_DOWN, 1f)
        jump(GLFW.GLFW_KEY_UP, 2f)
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
            val next = frame()
            val section = next.nodes.first { it.id == "segment-sections-intro" }
            val rect = next.layout[section].rect
            val cx = rect.x + rect.width / 2f
            val cy = rect.y + rect.height / 2f
            surface.runtime.mouseClicked(cx, cy, 0)
            surface.runtime.mouseReleased(cx, cy, 0)
            frame()
            assertTrue(surface.runtime.keyPressed(GLFW.GLFW_KEY_DELETE, 0, 0))
            assertEquals(listOf("middle"), doc.animation.sections.map { it.id })
        }
    }

    @Test
    fun `a section cannot be nudged into its neighbor`() {
        timeline.selectSegment(sections, sections.segments.first())
        timeline.nudgeSelectedSegments(0.25f)
        assertEquals(1f, timeline.selectedSegment!!.start)
        assertEquals(source, doc.animation)
        shortcut(GLFW.GLFW_KEY_D)
        assertEquals(3f, doc.animation.sections.last().start)
        assertTrue(TimelineKeys.handle(timeline, GLFW.GLFW_KEY_DELETE, 0))
        assertEquals(source, doc.animation)
    }
}
