package ru.hollowhorizon.hollowengine.client.ui.panels

import org.joml.Matrix4f
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanelPicking
import ru.hollowhorizon.hollowengine.client.ui.render.panelToScreen
import kotlin.test.*

class UiPanelPickingTest {
    @Test
    fun `panel backdrop projects both faces into top left screen coordinates`() {
        val projection = Matrix4f().perspective(1.5707964f, 1f, 0.1f, 10f)
        for (facing in listOf(1f, -1f)) {
            val model = Matrix4f().translation(0f, 0f, -2f).scale(facing * 2f, 1f, facing)
            val uv = panelToScreen(Matrix4f(), projection, model, 200f, 100f, true)
            val left = uv.transformProject(Vector3f(0f, 0f, 0f))
            val right = uv.transformProject(Vector3f(200f, 100f, 0f))
            assertEquals(0.25f, left.x, 0.00001f)
            assertEquals(0.375f, left.y, 0.00001f)
            assertEquals(0.75f, right.x, 0.00001f)
            assertEquals(0.625f, right.y, 0.00001f)
        }
    }

    @Test
    fun `entity in front of panel blocks interaction even beyond vanilla reach`() {
        assertTrue(UiPanelPicking.isOccluded(10.0, null, 8.0))
        assertTrue(UiPanelPicking.isOccluded(5.0, null, 4.99))
    }

    @Test
    fun `entity behind panel does not block interaction`() {
        assertFalse(UiPanelPicking.isOccluded(5.0, null, 6.0))
        assertFalse(UiPanelPicking.isOccluded(5.0, null, null))
    }

    @Test
    fun `block face tolerance does not let interactions pass through entities`() {
        assertFalse(UiPanelPicking.isOccluded(5.0, 4.99, null))
        assertTrue(UiPanelPicking.isOccluded(5.0, 4.9, null))
        assertTrue(UiPanelPicking.isOccluded(5.0, 4.99, 4.99))
    }

    @Test
    fun `translated and scaled panels report world distance and normalized coordinates`() {
        val placement = Matrix4f().translation(3f, 4f, 0f).scale(2f, 4f, 1f)
        val hit = assertNotNull(UiPanelPicking.hitOf(placement, 3.5, 5.0, 7.0, Vector3f(0f, 0f, -1f)))

        assertEquals(7.0, hit.first, 0.000001)
        assertEquals(0.75f, hit.second.first, 0.000001f)
        assertEquals(0.25f, hit.second.second, 0.000001f)
    }

    @Test
    fun `back facing panels and rays outside the panel cannot be selected`() {
        val placement = Matrix4f()
        assertNull(UiPanelPicking.hitOf(placement, 0.0, 0.0, -2.0, Vector3f(0f, 0f, 1f)))
        assertNull(UiPanelPicking.hitOf(placement, 0.0, 0.0, 2.0, Vector3f(0f, 0f, 1f)))
        assertNull(UiPanelPicking.hitOf(placement, 2.0, 0.0, 2.0, Vector3f(0f, 0f, -1f)))
    }
}
