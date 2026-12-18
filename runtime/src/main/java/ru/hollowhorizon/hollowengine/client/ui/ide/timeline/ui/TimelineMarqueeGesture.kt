package ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui

import androidx.compose.runtime.*
import kotlinx.coroutines.isActive
import ru.hollowhorizon.hollowengine.client.ui.UiEvent
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineController
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineViewMode
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollHandle
import kotlin.math.abs
import kotlin.math.min

/** The anchor follows the data; the opposite corner stays under the pointer as the viewport moves. */
internal class TimelineMarqueeGesture(
    private val controller: TimelineController,
    private val scroll: UiScrollHandle,
) {
    private val graph get() = controller.viewMode == TimelineViewMode.CURVES
    private var time = 0f
    private var ordinate = 0f
    private var additive = false
    private var startX = 0f
    private var startY = 0f
    private var x by mutableFloatStateOf(0f)
    private var y by mutableFloatStateOf(0f)
    private var pressed = false
    var dragging by mutableStateOf(false)
        private set

    fun begin(event: UiEvent) {
        pressed = true
        dragging = false
        time = controller.timeAtX(event.localX)
        ordinate = if (graph) curveYToValue(event.localY, controller.curveValueCenter, controller.curveValueSpan,
            scroll.viewport.height) else event.localY
        startX = event.localX - scroll.offsetX
        startY = event.localY - scroll.offsetY
        additive = event.isAdditiveSelection()
        if (!additive) controller.clearSelection()
    }

    fun drag(event: UiEvent) {
        if (!pressed) return
        val scale = scroll.screenScale
        x = startX + event.dragTotalX / scale
        y = startY + event.dragTotalY / scale
        if (abs(x - startX) > MinDragUnit || abs(y - startY) > MinDragUnit) dragging = true
        event.consume()
    }

    val clickedRowY: Float? get() = ordinate.takeIf { pressed && !graph && !dragging && !additive }

    fun finish(): TimelineMarquee? {
        val result = bounds()
        pressed = false
        dragging = false
        return result
    }

    fun bounds(): TimelineMarquee? {
        if (!dragging) return null
        val viewport = scroll.viewport
        val anchorY = if (graph) curveValueToY(ordinate, controller.curveValueCenter, controller.curveValueSpan,
            viewport.height) else ordinate
        return TimelineMarquee(
            controller.timeX(time), anchorY,
            scroll.offsetX + x.coerceIn(0f, viewport.width),
            scroll.offsetY + y.coerceIn(0f, viewport.height), additive,
        )
    }

    fun advance(seconds: Float) {
        if (!dragging) return
        val dx = edgeSpeed(x, scroll.viewport.width) * seconds
        val dy = edgeSpeed(y, scroll.viewport.height) * seconds
        if (dx != 0f || (!graph && dy != 0f)) {
            scroll.jumpTo(
                x = (scroll.offsetX + dx).coerceIn(0f, scroll.range.x),
                y = (scroll.offsetY + dy).coerceIn(0f, scroll.range.y),
            )
        }
        if (graph && dy != 0f) {
            val axis = controller.curveAxis
            val span = controller.curveValueSpan
            axis.snapTo(controller.curveValueCenter - dy * span / scroll.viewport.height, span)
        }
    }

    private fun edgeSpeed(at: Float, size: Float): Float {
        if (size <= 0f) return 0f
        val band = min(36f, size * 0.25f)
        val fraction = (at - at.coerceIn(band, size - band)) / band
        return 700f * fraction.coerceIn(-1f, 1f)
    }
}

@Composable
internal fun rememberMarquee(controller: TimelineController, scroll: UiScrollHandle): TimelineMarqueeGesture {
    val gesture = remember(controller, scroll) { TimelineMarqueeGesture(controller, scroll) }
    if (gesture.dragging) LaunchedEffect(gesture) {
        var previous = withFrameNanos { it }
        while (isActive) {
            withFrameNanos { now ->
                gesture.advance(((now - previous) / 1e9f).coerceIn(0f, 0.05f))
                previous = now
            }
        }
    }
    return gesture
}
