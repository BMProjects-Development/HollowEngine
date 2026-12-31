package ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui

import androidx.compose.runtime.*
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect

private class CopyGesture(var origin: UiPointer, val pixelsPerSecond: Float, val pixelsPerValue: Float) {
    private var shiftX = 0f
    private var shiftY = 0f
    val onWrap: (Float, Float) -> Unit = { dx, dy ->
        shiftX += dx
        shiftY += dy
    }

    fun update(copy: KeyPlacement, event: UiEvent) {
        if (!origin.isKnown) origin = UiPointer(event.x, event.y)
        val dx = event.x + shiftX - origin.x
        val dy = event.y + shiftY - origin.y
        val start = copy.anchor.time
        val time = if (dx == 0f) start else snapTimelineTime(start + timelineTimeDelta(dx, pixelsPerSecond))
        copy.move(time - start, -dy / pixelsPerValue)
    }
}

@Composable
internal fun KeyPlacementOverlay(
    controller: TimelineController,
    copy: KeyPlacement,
    rows: List<TimelineRow>,
    width: Float,
    height: Float,
    scrollX: Float,
    scrollY: Float,
    viewport: UiRect,
    origin: UiPointer,
    refresh: () -> Unit,
) {
    val graph = controller.viewMode == TimelineViewMode.CURVES
    val pixels = controller.pixelsPerSecond
    val color = if (copy.valid) TimelineColors.Accent else TimelineColors.Recording
    val input = if (copy.followsPointer) {
        val gesture = remember(copy) {
            val start = origin.takeIf { viewport.contains(it.x, it.y) } ?: UiPointer.Unknown
            CopyGesture(start, pixels, curvePixelsPerValue(controller.curveValueSpan, height.coerceAtLeast(1f)))
        }
        val wrap = LocalUiPointerWrap.current
        DisposableEffect(gesture, wrap) {
            val start = gesture.origin
            if (start.isKnown) wrap?.hold(viewport, start.x, start.y, gesture.onWrap)
            onDispose { wrap?.release(gesture.onWrap) }
        }
        Modifier.input(hoverable = true, clickable = true)
            .onHover { gesture.update(copy, it) }
            .onPress {
                gesture.update(copy, it)
                controller.finishPlacement(it.button == GLFW.GLFW_MOUSE_BUTTON_LEFT)
                it.consume()
                refresh()
            }
    } else Modifier.inputTransparent()
    Box(id = "timeline-copy-preview", modifier = Modifier.position(0.px, 0.px).size(width.px, height.px).then(input)) {
        for (item in copy.items) {
            val x = controller.timeX(copy.time(item), pixels)
            val y = if (graph) {
                curveValueToY(copy.value(item), controller.curveValueCenter, controller.curveValueSpan, height)
            } else {
                val row = rows.firstOrNull { it.curve === item.curve } ?: continue
                row.y - TimelineRulerHeight + row.height * 0.5f
            }
            Box(modifier = Modifier.position((x - 5f).px, (y - 5f).px).size(10.px, 10.px)
                .shape(TimelineDiamondShape).shapeFill(color).inputTransparent())
        }
        Text(keyTimeLabel(copy.time), modifier = Modifier.position((scrollX + 8f).px, (scrollY + 6f).px)
            .padding(6.px, 2.px).background(TimelineColors.Panel).border(1.px, color, radius = 3f)
            .fontSize(9f).foreground(color).inputTransparent())
    }
}
