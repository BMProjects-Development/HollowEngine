package ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui

import androidx.compose.runtime.*
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.*

/** A fraction of the overflow, so resizing a row can never leave its text scrolled out of view. */
internal class TimelinePathPan {
    var position by mutableFloatStateOf(1f)
        private set

    fun scroll(event: UiEvent) {
        val wheel = if (event.modifiers and GLFW.GLFW_MOD_SHIFT != 0) event.rawScrollY else 0f
        val delta = event.rawScrollX + wheel
        if (delta == 0f) return
        position = (position - delta * TimelineScrollStep / event.width.coerceAtLeast(TimelineScrollStep)).coerceIn(0f, 1f)
        event.consume()
    }
}

@Composable
internal fun TimelinePathLabel(label: String, pan: TimelinePathPan) {
    val parts = remember(label) { label.split(" / ") }
    val position = pan.position
    val policy = remember(position) { pathMeasurePolicy(position) }
    Layout(
        modifier = Modifier.size(0.px, 100.percent).grow(1f).clip().inputTransparent(),
        measurePolicy = policy,
        content = {
            Text("…", tags = listOf("timeline-path-separator"))
            parts.forEachIndexed { index, part ->
                if (index > 0) Text("/", tags = listOf("timeline-path-separator"))
                Text(part, tags = listOf("timeline-row-label"))
            }
        },
    )
}

/** Prefer a complete suffix. While panning, expose the full path in the same fixed window. */
private fun pathMeasurePolicy(position: Float) = UiMeasurePolicy { children, constraints ->
    val items = children.map { it.measure(UiConstraints(maxHeight = constraints.maxHeight)) }
    val natural = items.sumOf { it.width.toDouble() }.toFloat() - items.first().width
    val width = constraints.constrainWidth(natural)
    val height = constraints.maxHeight.takeIf { it.isFinite() } ?: items.maxOf { it.height }
    val excess = (natural - width).coerceAtLeast(0f)
    layout(width, height) {
        var x = -position * excess
        var start = 1
        if (excess > 0f && position == 1f && items.size > 2) {
            val dots = items.first()
            var room = width - dots.width
            for (end in items.lastIndex downTo 3 step 2) {
                room -= items[end].width + items[end - 1].width
                if (room < 0f) break
                start = end - 1
            }
            if (start > 1) {
                dots.place(0f, (height - dots.height) / 2f)
                x = dots.width
            }
        }
        for (index in start..items.lastIndex) {
            val item = items[index]
            item.place(x, (height - item.height) / 2f)
            x += item.width
        }
    }
}
