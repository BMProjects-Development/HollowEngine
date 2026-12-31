package ru.hollowhorizon.hollowengine.client.ui.testing

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.test.runTest
import org.lwjgl.glfw.GLFW.GLFW_KEY_BACKSPACE
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.Button
import kotlin.test.*

class UiProbeTest {
    @Test
    fun `a covered button cannot click the overlay and crops stop at the viewport`() = runTest {
        var clicks = 0
        UiProbe(HollowUiSurface(), 180, 90, {}) { _, bounds, _ ->
            assertEquals(180f, bounds?.width)
        }.use { probe ->
            probe.content {
                Box(modifier = Modifier.size(180.px, 90.px).clip(true)) {
                    Button("Below", id = "below", modifier = Modifier.size(250.px, 36.px)) { clicks++ }
                    Button("Above", id = "above", modifier = Modifier.size(180.px, 36.px)) { clicks++ }
                }
            }
            probe.frames()
            probe.capture(selector = "#below")
            assertFailsWith<IllegalStateException> { probe.click("#below") }
            assertEquals(0, clicks)
            probe.click("Above")
            assertEquals(1, clicks)
        }
    }

    @Test
    fun `a scenario clicks, drags past the edge, types and inspects a recomposed surface`() = runTest {
        var count by mutableStateOf(0)
        var field by mutableStateOf("")
        var travel = 0f
        var wheel = 0f
        val probe = UiProbe(HollowUiSurface(), 320, 200, {}) { _, bounds, _ ->
            assertEquals(120f, bounds?.width)
        }
        probe.use {
            probe.content {
                Column {
                    Button("Add", id = "add", modifier = Modifier.size(120.px, 26.px)) { count++ }
                    Text("Count $count")
                    Box(id = "bar", modifier = Modifier.size(80.px, 28.px).input(draggable = true)
                        .onDrag { travel = it.dragTotalX }.onScroll { wheel = it.rawScrollY })
                    TextField(field, { field = it }, id = "name", modifier = Modifier.size(160.px, 26.px))
                }
            }
            probe.frames(2)
            probe.click("#add")
            assertEquals(1, count)
            assertEquals("Count 1", probe.node("Count 1").text)
            probe.capture(selector = "#add")
            val bar = probe.node("#bar")
            probe.scroll(bar.x, bar.y, 2f)
            assertEquals(2f, wheel)
            probe.press(bar.x, bar.y)
            probe.dragTo(bar.x + 123f, bar.y)
            probe.release()
            assertEquals(123f, travel, 0.01f)
            probe.click("#name")
            probe.type("abc")
            probe.key(GLFW_KEY_BACKSPACE)
            assertEquals("ab", field)
        }
    }

    @Test
    fun `ambiguous selectors cannot click a different row`() = runTest {
        var clicks = 0
        UiProbe(HollowUiSurface(), 320, 160, {}) { _, _, _ -> }.use { probe ->
            probe.content { Column { repeat(2) { Button("Open", id = "row-$it") { clicks++ } } } }
            probe.frames()
            assertFailsWith<IllegalArgumentException> { probe.click(".button") }
            assertEquals(0, clicks)
            assertEquals(2, probe.find(".button").size)
        }
    }
}
