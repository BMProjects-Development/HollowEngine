package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import org.junit.jupiter.api.io.TempDir
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.projectFiles
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.widgets.ContextMenu
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuSearch
import java.io.File
import kotlin.test.*

class ClipMenuTest {
    @Test
    fun `project search includes deeply nested animation files and skips cached copies`(@TempDir root: File) {
        fun create(path: String) = root.resolve(path).apply {
            parentFile.mkdirs()
            createNewFile()
        }
        val animation = create("assets/demo/animations/actors/hero/combat/attacks/sword/heavy/run.anim")
        create("cache/actors/run.anim")
        assertEquals(listOf(animation), projectFiles(root).toList())
    }

    @Test
    fun `typing and arrow navigation reveal and activate a match below the first screen`() {
        var selected: String? = null
        val items = clipMenuItems((1..80).map { "demo:actors/run$it.anim" }) { selected = it }
        HollowUiSurface().use { surface ->
            surface.setContent {
                ContextMenu(id = "clips", anchorBounds = UiRect(5f, 5f, 0f, 0f), items = items, search = "Search")
            }
            var time = 0L
            fun frame() = surface.frame(400f, 240f, -1f, -1f, time.also { time += 32_000_000L })
            repeat(6) { frame() }
            assertTrue(surface.runtime.charTyped('r', 0))
            repeat(3) { frame() }
            repeat(13) {
                repeat(5) { surface.runtime.keyPressed(GLFW.GLFW_KEY_DOWN, 0, 0) }
                frame()
            }
            val current = frame()
            val popup = current.layout[assertNotNull(current.nodeByIdentifier("clips-popup"))]
            val row = current.layout[assertNotNull(current.nodeByIdentifier("clips-found-65"))].rect
            assertTrue(row.y >= popup.rect.y && row.y + row.height <= popup.rect.y + popup.rect.height + 0.1f)
            surface.runtime.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0)
            assertEquals("demo:actors/run66.anim", selected)
        }
    }

    @Test
    fun `search reaches every clip by name and path and selects the exact source`() {
        val refs = (1..100).map { "demo:actors/hero/run$it.anim" } + "demo:actors/npc/run1.anim"
        var selected: String? = null
        val items = clipMenuItems(refs) { selected = it }
        assertEquals(refs.size, items.size)
        assertEquals(refs.size, UiMenuSearch.find(items, "run").size)
        assertEquals(100, UiMenuSearch.find(items, "hero RUN").size)
        assertNotEquals(items.first().label, items.last().label)
        UiMenuSearch.find(items, "npc run1").single().item.onClick()
        assertEquals(refs.last(), selected)
    }

    @Test
    fun `a long clip picker scrolls within a short viewport`() {
        val items = clipMenuItems((1..80).map { "demo:actors/run$it.anim" }) {}
        HollowUiSurface().use { surface ->
            surface.setContent {
                ContextMenu(id = "clips", anchorBounds = UiRect(5f, 5f, 0f, 0f), items = items, search = "Search")
            }
            var time = 0L
            fun layout() = surface.frame(400f, 240f, -1f, -1f, time.also { time += 32_000_000L }).let {
                it.layout[assertNotNull(it.nodeByIdentifier("clips-popup"))]
            }
            repeat(6) { layout() }
            val popup = layout()
            assertTrue(popup.rect.height <= 240f && popup.scrollRange.y > 0f, popup.toString())
            surface.runtime.mouseScrolled(popup.rect.x + 5f, popup.rect.y + 40f, 0f, -1f, GLFW.GLFW_MOD_CONTROL)
            repeat(4) { layout() }
            assertTrue(layout().scrollOffset.y > 0f)
        }
    }
}
