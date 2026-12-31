package ru.hollowhorizon.hollowengine.client.ui.widgets

import androidx.compose.runtime.mutableStateOf
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.history.SnapshotStep
import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorPanel
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorTarget
import ru.hollowhorizon.hollowengine.client.ui.style.compileHss
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NumberFieldSyncTest {
    @Test
    fun `inspector drag updates live and ends one undo step outside the field or on removal`() {
        val history = UndoHistory()
        val value = mutableStateOf(1.0)
        val visible = mutableStateOf(true)
        val target = InspectorTarget("test", "Inspector", history = history) {
            if (visible.value) NumberField(value.value, id = "n", step = 1.0,
                modifier = Modifier.size(120.px, 22.px)) { next ->
                history.record(SnapshotStep(value, UndoLabel.EDIT, value.value, { value.value }, { value.value = it }))
                value.value = next
            }
        }
        val styles = compileHss(checkNotNull(javaClass.getResource("/assets/hollowengine/ui/styles/widgets.hss")).readText())
        HollowUiSurface(stylesheet = styles).use { surface ->
            surface.setContent { InspectorPanel(target, Modifier.size(240.px, 180.px)) }
            var time = 0L
            fun frame() = surface.frame(240f, 180f, -1f, -1f, time.also { time += 16_000_000L })
            fun drag() {
                val frame = frame()
                val rect = frame.layout[frame.nodes.single { it.id == "n-drag" }].rect
                val x = rect.x + rect.width * 0.5f
                val y = rect.y + rect.height * 0.5f
                assertEquals("n-drag", frame.hitTest(x, y)?.node?.id, rect.toString())
                surface.runtime.mouseClicked(x, y, 0)
                val start = value.value
                for (i in 1..4) {
                    assertTrue(surface.runtime.mouseDragged(x + i * 8f, y, 0, 8f, 0f, modifiers = 0))
                    frame()
                    assertEquals(start + i, value.value)
                }
            }
            drag()
            surface.runtime.mouseReleased(239f, 179f, 0)
            assertEquals(1, history.position)
            assertTrue(history.undo())
            assertEquals(1.0, value.value)
            assertTrue(history.redo())
            assertEquals(5.0, value.value)
            drag()
            visible.value = false
            frame()
            assertEquals(2, history.position)
            assertTrue(history.undo())
            assertEquals(5.0, value.value)
        }
    }

    private fun UiNode.spans(): List<String> =
        (if (this is SpanNode) listOf(text) else emptyList()) + children.flatMap { it.spans() }

    /** What was laid out for the spans, which is what is drawn. */
    private fun UiNode.laid(): List<String> =
        (if (this is SpanNode) listOf(lineLayout?.lines.orEmpty().joinToString("") { it.text }) else emptyList()) +
            children.flatMap { it.laid() }

    @Test
    fun `a value changed from outside is what the field shows`() {
        val value = mutableStateOf(1.0)
        HollowUiSurface().use { surface ->
            val root = surface.setContent {
                NumberField(value.value, id = "n", modifier = Modifier.size(100.px, 20.px)) { value.value = it }
            }
            surface.frame(200f, 100f, -1f, -1f, 0L)
            assertEquals(listOf("1"), root.spans())
            assertEquals(listOf("1"), root.laid())
            value.value = 5.0
            surface.frame(200f, 100f, -1f, -1f, 16_000_000L)
            assertEquals(listOf("5"), root.spans())
            assertEquals(listOf("5"), root.laid())
        }
    }
}
