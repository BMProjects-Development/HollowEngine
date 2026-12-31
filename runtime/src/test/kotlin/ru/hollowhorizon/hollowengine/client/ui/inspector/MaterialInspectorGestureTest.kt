package ru.hollowhorizon.hollowengine.client.ui.inspector

import androidx.compose.runtime.mutableStateOf
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.history.SnapshotStep
import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.style.compileHss
import kotlin.test.*

class MaterialInspectorGestureTest {
    @Test
    fun `a remote slider publishes once on release with the latest document and supports undo and typed input`() {
        val history = UndoHistory()
        val value = mutableStateOf(0.1f)
        val version = mutableStateOf(1)
        val sent = mutableListOf<Int>()
        val target = InspectorTarget("material", "Material", history = history) {
            val current = version.value
            MaterialNumberField(value.value, "metal", "Metallic", min = 0f, max = 1f, remote = true) { next ->
                sent += current
                history.record(SnapshotStep(value, UndoLabel.EDIT, value.value, { value.value }, { value.value = it }))
                value.value = next
            }
        }
        val styles = compileHss(checkNotNull(javaClass.getResource("/assets/hollowengine/ui/styles/widgets.hss")).readText())
        HollowUiSurface(stylesheet = styles).use { surface ->
            surface.setContent { InspectorPanel(target, Modifier.size(240.px, 180.px)) }
            var time = 0L
            fun frame() = surface.frame(240f, 180f, -1f, -1f, time.also { time += 16_000_000L })
            val first = frame()
            val rect = first.layout[first.nodes.single { it.id == "metal-drag" }].rect
            val x = rect.x + rect.width * 0.5f
            val y = rect.y + rect.height * 0.5f
            val ui = surface.runtime
            ui.mouseClicked(x, y, 0)
            for (step in 1..3) {
                assertTrue(ui.mouseDragged(x + step * 10f, y, 0, 10f, 0f, modifiers = 0))
                frame()
            }
            assertTrue(sent.isEmpty())
            version.value = 2
            frame()
            ui.mouseReleased(239f, 179f, 0)
            val dragged = value.value
            assertTrue(dragged > 0.1f)
            assertEquals(listOf(2), sent)
            assertEquals(1, history.position)
            assertTrue(history.undo())
            assertEquals(0.1f, value.value)
            assertTrue(history.redo())
            assertEquals(dragged, value.value)
            frame()
            ui.mouseClicked(x, y, 0)
            ui.mouseReleased(x, y, 0)
            frame()
            for (char in "0.625") assertTrue(ui.charTyped(char, 0))
            ui.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0)
            frame()
            assertEquals(0.625f, value.value)
            assertEquals(listOf(2, 2), sent)
            assertEquals(2, history.position)
            assertTrue(history.undo())
            assertEquals(dragged, value.value)
        }
    }
}
