package ru.hollowhorizon.hollowengine.client.gui.timeline.ui

import org.junit.jupiter.api.Test
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.HollowUiFrame
import ru.hollowhorizon.hollowengine.client.ui.HollowUiSurface
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.*
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.HollowTimelineEditor
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.timelineRows
import ru.hollowhorizon.hollowengine.client.ui.style.compileHss
import ru.hollowhorizon.hollowengine.client.ui.style.scale
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HollowTimelinePointerTest {
    @Test
    fun `auto key opens the recorded group and scrolls the correct track list in either view`() {
        for (mode in TimelineViewMode.entries) {
            val controller = TimelineController()
            controller.viewMode = mode
            controller.isRecording = true
            repeat(40) { i ->
                controller.addProperty(listOf("Body"), AnimProperty("p$i", "Property $i", FloatPropertyType(), 0f))
            }
            val path = listOf("Arm", "Hand")
            val property = controller.addProperty(path, AnimProperty("weight", "Weight", FloatPropertyType(), 0f))
            controller.group(path).isCollapsed = true
            controller.group(path.take(1)).isCollapsed = true
            HollowUiSurface().use { surface ->
                surface.setContent { HollowTimelineEditor(controller, refresh = {}) }
                var time = 0L
                fun frame() = surface.frame(900f, 280f, -1f, -1f, time.also { time += 16_000_000L })
                frame()
                frame()
                fun recordedRowY(): Float {
                    repeat(3) { frame() }
                    val view = frame()
                    val viewport = view.layout[view.nodes.single { it.id == "timeline-lane-viewport" }].rect
                    val row = timelineRows(controller, mode == TimelineViewMode.CURVES).single { it.property === property }
                    val header = view.nodes.single { it.id == "header-${row.id}" }
                    val rect = view.layout[header].rect
                    assertTrue(rect.y >= viewport.y && rect.y + rect.height <= viewport.y + viewport.height, "$mode $rect")
                    return rect.y
                }
                controller.recordKeys(property, mapOf(0 to 1f))
                val y = recordedRowY()
                controller.recordKeys(property, mapOf(0 to 2f))
                assertEquals(y, recordedRowY())
                assertEquals(mode, controller.viewMode)
            }
        }
    }

    @Test
    fun `marquee follows a stationary pointer past virtualized rows and across time`() {
        val controller = TimelineController().apply {
            workAreaEnd = 30f
            pixelsPerSecond = 100f
        }
        val curves = List(80) { i ->
            controller.addProperty(listOf("Body"), AnimProperty("p$i", "Property $i", FloatPropertyType(), 0f))
                .curves.single().apply { keyframes.addAll(listOf(Keyframe(1f, 0f), Keyframe(8f, 1f))) }
        }
        HollowUiSurface().use { surface ->
            surface.setContent { HollowTimelineEditor(controller, refresh = {}) }
            var time = 0L
            fun frame() = surface.frame(800f, 280f, -1f, -1f, time.also { time += 16_000_000L })
            frame()
            val initial = frame()
            val viewport = initial.layout[initial.nodes.single { it.id == "timeline-lane-viewport" }].rect
            val startX = viewport.x + 42f
            val startY = viewport.y + 8f
            val endX = viewport.x + viewport.width - 4f
            val endY = viewport.y + viewport.height - 4f
            assertTrue(surface.runtime.mouseClicked(startX, startY, 0), "Start marquee")
            surface.runtime.mouseDragged(endX, endY, 0, endX - startX, endY - startY, 0)
            repeat(60) { frame() }
            val moved = frame()
            assertTrue(moved.nodes.none { it.id == "lane-timeline-group-${System.identityHashCode(controller.groups.single())}" }, "First row should have scrolled away")
            surface.runtime.mouseReleased(endX, endY, 0)
            assertTrue(controller.isSelected(curves.first().keyframes.first()), "Start key")
            assertTrue(controller.isSelected(curves[20].keyframes.last()), "Key beyond both initial edges")
            assertTrue(!controller.isSelected(curves.last().keyframes.last()), "Key outside the marquee")

            val right = endX - 40f
            val bottom = endY - 40f
            val left = viewport.x + 4f
            val top = viewport.y + 4f
            assertTrue(surface.runtime.mouseClicked(right, bottom, 0))
            surface.runtime.mouseDragged(left, top, 0, left - right, top - bottom, 0)
            repeat(70) { frame() }
            surface.runtime.mouseReleased(left, top, 0)
            assertTrue(controller.isSelected(curves.first().keyframes.first()), "Reverse drag to the origin")
            assertTrue(controller.isSelected(curves[20].keyframes.last()), "Reverse drag anchor")
        }
    }

    @Test
    fun `recording respects the track filter and visible toggles can be edited on their lane`() {
        val controller = TimelineController()
        val property = controller.addProperty(listOf("Smoke", "Emitter"), AnimProperty("enabled", "Active", TogglePropertyType, 1f))
        val curve = property.curves.single()
        controller.isRecording = true
        controller.applyCurrentTime(1f)
        controller.trackSearchQuery = "other"
        controller.recordKeys(property, mapOf(0 to 0f))
        HollowUiSurface().use { surface ->
            surface.setContent { HollowTimelineEditor(controller, refresh = {}) }
            val first = surface.frame(900f, 450f, -1f, -1f, 0L)
            assertTrue(first.timelineKeyframes().isEmpty())
            assertEquals("other", controller.trackSearchQuery)
            fun click(x: Float, y: Float) {
                surface.runtime.mouseClicked(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT)
                surface.runtime.mouseReleased(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT)
            }
            controller.trackSearchQuery = "Active"
            val frame = surface.frame(900f, 450f, -1f, -1f, 16_000_000L)
            val key = frame.layout[frame.timelineKeyframes().last()].rect
            val x = key.x + key.width / 2f
            val y = key.y + key.height / 2f
            click(x, y)
            surface.frame(900f, 450f, x, y, 32_000_000L)
            click(x, y)
            assertEquals(1f, curve.keyAt(1f)?.value)
            property.isLocked = true
            val edits = controller.history.position
            controller.recordKeys(property, mapOf(0 to 0f))
            assertEquals(edits, controller.history.position)
            assertEquals(1f, curve.keyAt(1f)?.value)
        }
    }

    @Test
    fun `duplicate moves by pointer displacement until click or escape`() {
        val (controller, curve) = timelineWithKeys(1f, 1.5f)
        controller.select(curve.keyframes.toList(), additive = false)
        HollowUiSurface().use { surface ->
            surface.setContent {
                HollowTimelineEditor(controller, refresh = {}, onKeyInput = { key, mods ->
                    TimelineKeys.handle(controller, key, mods)
                })
            }
            val first = surface.frame(900f, 450f, -1f, -1f, 0L)
            val rect = first.layout[first.timelineKeyframes().first()].rect
            val x = rect.x + rect.width * 0.5f + controller.pixelsPerSecond
            val y = rect.y + rect.height * 0.5f
            val endX = x + controller.pixelsPerSecond
            fun duplicate(time: Long) {
                surface.frame(900f, 450f, x, y, time)
                assertTrue(surface.runtime.keyPressed(GLFW.GLFW_KEY_D, 0, GLFW.GLFW_MOD_CONTROL))
                surface.frame(900f, 450f, x, y, time + 16_000_000L)
                assertEquals(1f, checkNotNull(controller.placement).time)
                surface.frame(900f, 450f, endX, y, time + 32_000_000L)
                assertEquals(2, curve.keyframes.size)
                assertEquals(2f, checkNotNull(controller.placement).time, 0.001f)
            }
            duplicate(16_000_000L)
            assertTrue(surface.runtime.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0))
            assertEquals(2, controller.selectedKeyframes.size)
            assertEquals(0, controller.history.position)
            duplicate(96_000_000L)
            assertTrue(surface.runtime.mouseClicked(endX, y, GLFW.GLFW_MOUSE_BUTTON_LEFT))
            surface.runtime.mouseReleased(endX, y, GLFW.GLFW_MOUSE_BUTTON_LEFT)
            assertEquals(listOf(1f, 1.5f, 2f, 2.5f), curve.keyframes.map { it.time })
            assertTrue(controller.history.undo())
            assertEquals(listOf(1f, 1.5f), curve.keyframes.map { it.time })
            assertTrue(controller.history.redo())
            assertEquals(4, curve.keyframes.size)
        }
    }

    @Test
    fun `graph duplicate uses both deltas from the shortcut even when the pointer starts away from a key`() {
        val (controller, curve) = timelineWithKeys(1f)
        controller.viewMode = TimelineViewMode.CURVES
        controller.select(curve.keyframes.toList(), additive = false)
        HollowUiSurface().use { surface ->
            surface.setContent {
                HollowTimelineEditor(controller, refresh = {}, onKeyInput = { key, mods ->
                    TimelineKeys.handle(controller, key, mods)
                })
            }
            val first = surface.frame(900f, 450f, -1f, -1f, 0L)
            val rect = first.layout[first.nodes.single { it.id == "timeline-lane-viewport" }].rect
            val x = rect.x + rect.width * 0.4f
            val y = rect.y + rect.height * 0.7f
            surface.frame(900f, 450f, x, y, 16_000_000L)
            assertTrue(surface.runtime.keyPressed(GLFW.GLFW_KEY_D, 0, GLFW.GLFW_MOD_CONTROL))
            val endX = x + controller.pixelsPerSecond
            val endY = y - rect.height * 0.2f
            surface.frame(900f, 450f, endX, endY, 32_000_000L)
            surface.frame(900f, 450f, endX, endY, 48_000_000L)
            assertTrue(surface.runtime.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0))
            assertEquals(2, curve.keyframes.size)
            val copy = curve.keyframes.last()
            assertEquals(2f, copy.time, 0.001f)
            assertEquals(controller.curveValueSpan * 0.2f, copy.value, 0.001f)
        }
    }

    @Test
    fun `a single click on a channel name selects its keys and scene selection marks its rows`() {
        val (controller, curve) = timelineWithKeys(1f, 2f)
        controller.groups.single().isSelected = true
        HollowUiSurface().use { surface ->
            surface.setContent { HollowTimelineEditor(controller, refresh = {}) }
            val frame = surface.frame(800f, 500f, -1f, -1f, 0L)
            val header = frame.nodes.single { it.id?.startsWith("header-timeline-property-") == true }
            assertTrue("scene-selected" in header.tags)
            val rect = frame.layout[header].rect
            val x = rect.x + 40f
            val y = rect.y + rect.height * 0.5f
            surface.runtime.mouseClicked(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT)
            surface.runtime.mouseReleased(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT)
            assertEquals(curve.keyframes.toSet(), controller.selectedKeyframes.toSet())
            val selected = surface.frame(800f, 500f, x, y, 100_000_000L)
            assertTrue("focused" in selected.nodes.single { it.id == header.id }.tags)
        }
    }

    @Test
    fun `ctrl click on empty lane keeps the keyframe selection`() {
        val (controller, curve) = timelineWithKeys(1f, 2f)
        controller.selectedKeyframes.addAll(curve.keyframes)

        HollowUiSurface().use { surface ->
            surface.setContent { HollowTimelineEditor(controller, refresh = {}) }
            val frame = surface.frame(800f, 500f, -1f, -1f, 0L)
            val lane = frame.nodes.single { node ->
                node.id?.startsWith("lane-") == true &&
                        frame.layout.childrenOf(node).any { "timeline-keyframe" in it.tags }
            }
            val laneRect = frame.layout[lane].rect
            val keyframeRight = frame.timelineKeyframes()
                .maxOf { keyframe -> frame.layout[keyframe].rect.let { it.x + it.width } }
            val x = keyframeRight + 24f
            val y = laneRect.y + laneRect.height * 0.5f

            assertTrue(surface.runtime.mouseClicked(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_MOD_CONTROL))
            assertEquals(curve.keyframes.toSet(), controller.selectedKeyframes.toSet())

            assertTrue(surface.runtime.mouseClicked(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT))
            assertTrue(controller.selectedKeyframes.isEmpty())
        }
    }

    @Test
    fun `close keyframes have disjoint hit regions and animate only the hovered visual`() {
        val (controller, _) = timelineWithKeys(1f, 1.04f)
        HollowUiSurface(stylesheet = widgetStyles()).use { surface ->
            surface.setContent { HollowTimelineEditor(controller, refresh = {}) }
            var frame = surface.frame(800f, 500f, -1f, -1f, 0L)
            var keyframes = frame.timelineKeyframes()
            val firstVisualRect = frame.layout[keyframes[0]].rect
            val x = firstVisualRect.x + firstVisualRect.width * 0.5f
            val y = firstVisualRect.y + firstVisualRect.height * 0.5f

            frame = surface.frame(800f, 500f, x, y, 16_000_000L)

            surface.frame(800f, 500f, x, y, 32_000_000L)
            frame = surface.frame(800f, 500f, x, y, 112_000_000L)
            keyframes = frame.timelineKeyframes()
            val hoveredScale = keyframes[0].resolvedSnapshot.scale.x
            val neighbourScale = keyframes[1].resolvedSnapshot.scale.x

            assertTrue(hoveredScale > 1f && hoveredScale < 1.12f, "hover transition was not in progress: $hoveredScale")
            assertEquals(1f, neighbourScale, 0.001f, "hovering one keyframe must not animate its neighbour")

            frame = surface.frame(800f, 500f, x, y, 240_000_000L)
            keyframes = frame.timelineKeyframes()
            assertEquals(1.12f, keyframes[0].resolvedSnapshot.scale.x, 0.001f)
            assertEquals(1f, keyframes[1].resolvedSnapshot.scale.x, 0.001f)
        }
    }

    @Test
    fun `hovering one key across a multi-channel rig animates only that key`() {
        val controller = TimelineController()
        val translation = controller.addProperty(
            listOf("Camera", "Transform"),
            AnimProperty("camera.translation", "Translation", TranslationPropertyType(), Vec3f.ZERO),
        )
        val fov = controller.addProperty(
            listOf("Camera", "Lens"),
            AnimProperty("camera.fov", "FOV", FloatPropertyType("FOV"), 70f),
        )
        listOf(translation, fov).forEach { property ->
            property.curves.forEach { curve ->
                listOf(0.5f, 1.5f, 2.5f).forEach { time -> curve.keyframes += Keyframe(time, time) }
            }
        }

        HollowUiSurface(stylesheet = widgetStyles()).use { surface ->
            surface.setContent { HollowTimelineEditor(controller, refresh = {}) }
            surface.frame(900f, 600f, -1f, -1f, 0L)
            var frame = surface.frame(900f, 600f, -1f, -1f, 16_000_000L)
            val keyframes = frame.timelineKeyframes()
            assertTrue(keyframes.size >= 8, "expected a key per channel per moment, got ${keyframes.size}")

            val target = frame.layout[keyframes[keyframes.size / 2]].rect
            val x = target.x + target.width * 0.5f
            val y = target.y + target.height * 0.5f
            surface.frame(900f, 600f, x, y, 32_000_000L)
            surface.frame(900f, 600f, x, y, 112_000_000L)
            frame = surface.frame(900f, 600f, x, y, 400_000_000L)

            val scaled = frame.timelineKeyframes().filter { it.resolvedSnapshot.scale.x > 1.001f }
            assertEquals(1, scaled.size, "hover at $x,$y landed on ${scaled.size} keys")

            translation.curves.first().isListed = false
            surface.frame(900f, 600f, x, y, 420_000_000L)
            frame = surface.frame(900f, 600f, x, y, 700_000_000L)
            val afterCollapse = frame.timelineKeyframes().count { it.resolvedSnapshot.scale.x > 1.001f }
            assertTrue(afterCollapse <= 1, "restructuring the rows left $afterCollapse keys hovered")
        }
    }

    private fun timelineWithKeys(vararg times: Float): Pair<TimelineController, ChannelCurve> {
        val controller = TimelineController()
        val property = controller.addProperty(
            listOf("Test"),
            AnimProperty("test.value", "Value", FloatPropertyType(), 0f),
        )
        val curve = property.curves.first()
        times.forEachIndexed { index, time -> curve.keyframes += Keyframe(time, index.toFloat()) }
        controller.selectedKeyframes.clear()
        return controller to curve
    }

    private fun widgetStyles() = compileHss(
        checkNotNull(javaClass.getResource("/assets/hollowengine/ui/styles/widgets.hss")).readText(),
    )

    private fun HollowUiFrame.timelineKeyframes() = nodes
        .filter { "timeline-keyframe-visual" in it.tags }
        .sortedBy { layout[it].rect.x }
}
