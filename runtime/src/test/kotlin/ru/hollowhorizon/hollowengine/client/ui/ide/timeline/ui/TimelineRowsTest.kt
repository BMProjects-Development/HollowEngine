package ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui

import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.BaseUiNode
import ru.hollowhorizon.hollowengine.client.ui.UiEvent
import ru.hollowhorizon.hollowengine.client.ui.UiEventKind
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.AnimProperty
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ChannelSampling
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ChannelSpec
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.FloatPropertyType
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.Keyframe
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.PropertyType
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.SegmentLane
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineController
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineSegment
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineViewMode
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TranslationPropertyType
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.selectAllKeys
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollHandle
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.MutableColor
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TimelineRowsTest {
    @Test
    fun `hidden keyframes fade relative to their original opacity`() {
        val source = MutableColor(0.25f, 0.5f, 1f, 0.5f)
        val tint = source.timelineTint()
        source.set(Color.BLACK)

        assertEquals(Color(0.25f, 0.5f, 1f, 0.5f), keyframeColor(tint, selected = false, visible = true))
        assertEquals(Color(0.25f, 0.5f, 1f, 0.2f), keyframeColor(tint, selected = false, visible = false))
    }

    @Test
    fun `discrete tracks are omitted from curve editor rows`() {
        val timeline = TimelineController()
        val continuous = timeline.addProperty(listOf("node"), AnimProperty("size", "Size", FloatPropertyType(), 1f))
        val discrete = timeline.addProperty(listOf("node"), AnimProperty("mode", "Mode", StepPropertyType, 0f))

        val rows = timelineRows(timeline, curveEditorOnly = true)

        assertTrue(rows.any { it.property === continuous })
        assertFalse(rows.any { it.property === discrete })
    }

    @Test
    fun `pinned lanes and properties stay visible through filters and float to top`() {
        val timeline = TimelineController()
        val unpinnedLane = SegmentLane("events", "Events").apply { isFiltered = true }
        val pinnedLane = SegmentLane("clips", "Clips").apply {
            isFiltered = true
            isPinned = true
        }
        timeline.lanes += listOf(unpinnedLane, pinnedLane)

        val legPos = timeline.addProperty(listOf("Leg"), AnimProperty("leg.pos", "Position", FloatPropertyType(), 0f))
        val handRot = timeline.addProperty(listOf("Hand"), AnimProperty("hand.rot", "Rotation", FloatPropertyType(), 0f)).apply {
            isListed = false
            isPinned = true
        }

        timeline.trackSearchQuery = "nomatch"
        val rows = timelineRows(timeline)

        assertTrue(rows.any { it.lane === pinnedLane && it.pinned })
        assertFalse(rows.any { it.lane === unpinnedLane })
        assertTrue(rows.any { it.property === handRot && it.pinned })
        assertFalse(rows.any { it.property === legPos })
        assertEquals(pinnedLane, rows.first().lane)
    }

    @Test
    fun `looping segment computes cycle notches and whole-cycle snap points with speed and trimIn`() {
        val segment = TimelineSegment(
            id = "walk",
            start = 1f,
            length = 3.5f,
            label = "walk",
            color = Color("61AFEF"),
            trimIn = 0.2f,
            speed = 2f,
            sourceDuration = 1f,
            playMode = AnimationPlayMode.Loop,
        )

        val notches = segment.cycleNotchOffsets()
        assertTrue(notches.isNotEmpty())
        assertEquals(0.4f, notches[0], 1e-4f)
        assertEquals(0.9f, notches[1], 1e-4f)

        val snaps = TimelineSegment.cycleSnapEnds(
            anchorStart = 1f,
            anchorTrimIn = 0.2f,
            anchorSpeed = 2f,
            sourceDuration = 1f,
            maxReachTime = 3f,
        )
        assertEquals(listOf(1.4f, 1.9f, 2.4f, 2.9f), snaps.map { (it * 10f).toInt() / 10f })
    }

    @Test
    fun `marquee selects segments, cross-lane magnets collect all shown lanes, and S toggles stretch mode`() {
        val timeline = TimelineController()
        val laneA = SegmentLane("clips-a", "Clips A", arranged = true).apply {
            segments += TimelineSegment(
                id = "a1",
                start = 0f,
                length = 2f,
                label = "walk",
                color = Color("61AFEF"),
                sourceDuration = 2f,
                playMode = AnimationPlayMode.Loop,
                supportsTimeStretch = true,
            )
        }
        val laneB = SegmentLane("clips-b", "Clips B", arranged = true).apply {
            segments += TimelineSegment(
                id = "b1",
                start = 2.5f,
                length = 1.5f,
                label = "wave",
                color = Color("C678DD"),
                supportsTimeStretch = true,
            )
        }
        timeline.lanes += listOf(laneA, laneB)

        val rows = timelineRows(timeline)
        val marquee = TimelineMarquee(
            fromX = timeline.timeX(0f, 100f) - 5f,
            fromY = 0f,
            toX = timeline.timeX(4f, 100f) + 5f,
            toY = 200f,
            additive = false,
        )
        val picked = segmentsInMarquee(timeline, rows, 100f, marquee)
        assertEquals(2, picked.size)

        val excluded = Collections.newSetFromMap(IdentityHashMap<TimelineSegment, Boolean>()).apply {
            add(laneA.segments.first())
        }
        val magnets = collectSegmentMagnets(timeline, excluded)
        assertTrue(2.5f in magnets)
        assertTrue(4.0f in magnets)

        timeline.selectSegment(laneA, laneA.segments.first())
        val host = SegmentTransformHost()
        assertTrue(host.begin(timeline, SegmentTransformMode.STRETCH_LOOP, startPointerX = 200f, pxPerSec = 100f))
        assertEquals(SegmentTransformMode.STRETCH_LOOP, host.activeMode)
        host.trackPointer(400f)
        assertEquals(4f, laneA.segments.first().length, 1e-3f)
        assertEquals(1f, laneA.segments.first().speed, 1e-3f)

        assertTrue(host.key(timeline, GLFW.GLFW_KEY_S, 0, 100f))
        assertEquals(SegmentTransformMode.STRETCH_SPEED, host.activeMode)
        assertEquals(4f, laneA.segments.first().length, 1e-3f)
        assertEquals(0.5f, laneA.segments.first().speed, 1e-3f)

        assertTrue(host.key(timeline, GLFW.GLFW_KEY_ESCAPE, 0, 100f))
        assertFalse(host.isActive)
        assertEquals(2f, laneA.segments.first().length, 1e-3f)
        assertEquals(1f, laneA.segments.first().speed, 1e-3f)
    }

    @Test
    fun `visibleRows virtualizes large track lists to viewport window plus overscan`() {
        val timeline = TimelineController()
        for (i in 0 until 200) {
            timeline.addProperty(listOf("Bone_$i"), AnimProperty("bone-$i", "Pos", FloatPropertyType(), 0f))
        }
        val rows = timelineRows(timeline)
        assertEquals(200, rows.size)

        val topWindow = visibleRows(rows, scrollY = 0f, viewportHeight = 200f, overscan = 32f)
        val midWindow = visibleRows(rows, scrollY = 2500f, viewportHeight = 200f, overscan = 32f)

        assertTrue(topWindow.size in 8..30, "Expected compact top window, got ${topWindow.size}")
        assertTrue(midWindow.size in 8..30, "Expected compact mid window, got ${midWindow.size}")
        assertTrue(midWindow.none { it.id == topWindow.first().id })
    }

    @Test
    fun `timelineContentWidth stays linear and anchored to content rather than scroll offset`() {
        val timeline = TimelineController().apply {
            workAreaEnd = 10f
            pixelsPerSecond = 100f
        }
        val baseWidth = timeline.timelineContentWidth(viewportWidth = 800f)
        assertEquals(timeline.timeX(14f), baseWidth, 1e-3f)

        timeline.lanes += SegmentLane("clips", "Clips").apply {
            segments += TimelineSegment("c1", start = 0f, length = 20f, label = "walk", color = Color("3B82F6"))
        }
        val expandedWidth = timeline.timelineContentWidth(viewportWidth = 800f)
        assertEquals(timeline.timeX(25f), expandedWidth, 1e-3f)
    }

    @Test
    fun `dope sheet modal T and S transform selected keyframes with pointer wrap and undo`() {
        val timeline = TimelineController().apply {
            workAreaEnd = 10f
            pixelsPerSecond = 100f
        }
        val prop = timeline.addProperty(listOf("Node"), AnimProperty("x", "X", FloatPropertyType(), 0f))
        val curve = prop.curves.first()
        val k1 = Keyframe(1f, 0f)
        val k2 = Keyframe(3f, 1f)
        curve.keyframes += listOf(k1, k2)
        timeline.select(listOf(k1, k2), additive = false)

        val host = SegmentTransformHost().apply {
            viewport = UiRect(0f, 0f, 500f, 200f)
            content = UiRect(0f, 0f, 1000f, 200f)
            pointerX = timeline.timeX(2f, 100f)
            pointerY = 50f
        }

        assertTrue(host.key(timeline, GLFW.GLFW_KEY_T, 0, 100f))
        assertEquals(SegmentTransformMode.MOVE, host.activeMode)
        host.onWrap(100f, 0f)
        host.move(timeline.timeX(2f, 100f) + 50f) // +150px = +1.5s
        assertEquals(2.5f, k1.time, 1e-3f)
        assertEquals(4.5f, k2.time, 1e-3f)
        assertTrue(host.click(GLFW.GLFW_MOUSE_BUTTON_LEFT))
        assertFalse(host.isActive)
        assertEquals(2.5f, k1.time, 1e-3f)
        assertEquals(4.5f, k2.time, 1e-3f)

        assertTrue(timeline.history.undo())
        assertEquals(1f, k1.time, 1e-3f)
        assertEquals(3f, k2.time, 1e-3f)

        host.pointerX = timeline.timeX(2.5f, 100f) // 50px right of pivot 2.0s
        assertTrue(host.key(timeline, GLFW.GLFW_KEY_S, 0, 100f))
        host.move(timeline.timeX(3f, 100f)) // 100px right of pivot -> 2x scale
        assertEquals(0f, k1.time, 1e-3f)
        assertEquals(4f, k2.time, 1e-3f)
        assertTrue(host.key(timeline, GLFW.GLFW_KEY_ESCAPE, 0, 100f))
        assertFalse(host.isActive)
        assertEquals(1f, k1.time, 1e-3f)
        assertEquals(3f, k2.time, 1e-3f)

        host.pointerX = 800f
        host.pointerY = 50f
        assertFalse(host.key(timeline, GLFW.GLFW_KEY_T, 0, 100f))
        assertFalse(host.isActive)
    }

    @Test
    fun `filters narrow individual axes nested lanes and bulk selection together`() {
        val controller = TimelineController()
        val path = listOf("Rig", "Hand")
        val position = controller.addProperty(path, AnimProperty("p", "Position", TranslationPropertyType(), Vec3f.ZERO))
        val (x, y, z) = position.curves
        x.keyframes += Keyframe(1f, 4f)
        z.keyframes += Keyframe(2f, 8f)
        val lane = SegmentLane("clips", "Clips")
        controller.group(path).lanes += lane
        controller.onlyKeyed = true
        assertEquals(listOf(x, z), timelineRows(controller).mapNotNull { it.curve })
        assertTrue(controller.allShownLanes().isEmpty())
        lane.segments += TimelineSegment("jump", 0f, 1.5f, "Jump", Color("61AFEF"))
        controller.onlyAtPlayhead = true
        controller.applyCurrentTime(1f)
        assertEquals(listOf(lane), controller.allShownLanes())
        assertEquals(listOf(x), timelineRows(controller).mapNotNull { it.curve })
        controller.applyCurrentTime(2f)
        assertTrue(controller.allShownLanes().isEmpty())
        controller.selectAllKeys()
        assertEquals(z.keyframes.toList(), controller.selectedKeyframes.toList())
        controller.trackSearchQuery = "Position X"
        assertTrue(timelineRows(controller).isEmpty())
        controller.onlyAtPlayhead = false
        controller.selectAllKeys()
        assertEquals(x.keyframes.toList(), controller.selectedKeyframes.toList())
        controller.trackSearchQuery = ""
        y.keyframes += Keyframe(3f, 0f)
        assertEquals(listOf(x, y, z), timelineRows(controller).mapNotNull { it.curve })
    }

    @Test
    fun `zoom at the right edge never exposes space beyond the shaded content`() {
        val timeline = TimelineController().apply {
            workAreaEnd = 5f
            pixelsPerSecond = 35f
        }
        val width = 850f
        val scroll = UiScrollHandle().apply { viewport = UiRect(0f, 0f, width, 200f) }
        val zoom = TimelineZoomGlide()
        zoom.zoomBy(timeline, scroll, width, -10f)
        repeat(30) {
            zoom.advance((it + 1) * 16_000_000L, timeline, scroll)
            assertTrue(scroll.offsetX + width <= timeline.timelineContentWidth(width) + 0.001f)
        }
        assertTrue(scroll.offsetX > 0f)
    }

    @Test
    fun `graph marquee keeps its time and value during wheel zoom and pan`() {
        val controller = TimelineController().apply {
            viewMode = TimelineViewMode.CURVES
            pixelsPerSecond = 100f
            curveAxis.snapTo(0f, 20f)
        }
        val scroll = UiScrollHandle().apply { viewport = UiRect(0f, 0f, 600f, 200f) }
        val gesture = TimelineMarqueeGesture(controller, scroll)
        val press = UiEvent(UiEventKind.PRESS, BaseUiNode("box"), localX = 140f, localY = 80f)
        gesture.begin(press)
        gesture.drag(press.copy(kind = UiEventKind.DRAG, dragTotalX = 200f, dragTotalY = 118f))
        controller.pixelsPerSecond = 200f
        scroll.jumpTo(x = 75f)
        controller.curveAxis.snapTo(1f, 10f)
        gesture.advance(0.02f)
        val box = checkNotNull(gesture.finish())
        assertEquals(240f, box.fromX)
        assertEquals(415f, box.toX)
        assertTrue(controller.curveValueCenter < 1f)
        assertEquals(2f, curveYToValue(box.fromY, controller.curveValueCenter, 10f, 200f), 1e-4f)
        assertEquals(198f, box.toY)
    }

    private object StepPropertyType : PropertyType<Float> {
        override val id = "step"
        override val channels = listOf(ChannelSpec("Mode", Color("FFFFFF"), sampling = ChannelSampling.DISCRETE))

        override fun decompose(value: Float, into: FloatArray) {
            into[0] = value
        }

        override fun compose(values: FloatArray): Float = values[0]
    }
}
