package ru.hollowhorizon.hollowengine.client.ui.render

import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import kotlin.test.Test
import kotlin.test.assertEquals

class UiScissorTest {
    @Test
    fun `fractional clips cover the same pixel centers as a textured quad`() {
        fun bounds(start: Float) = UiRect(start, start, 60f, 60f).toScissorBounds(1f, 1f)
        assertEquals(ScissorBounds(10, 10, 60, 60), bounds(10.2f))
        assertEquals(ScissorBounds(10, 11, 60, 60), bounds(10.5f))
        assertEquals(ScissorBounds(11, 11, 60, 60), bounds(10.8f))
    }

    @Test
    fun `adjacent clips share one edge after scaling and a subpixel gap can cover no samples`() {
        val left = UiRect(-1f, 0f, 4.25f, 4f).toScissorBounds(3f, 2f)
        val right = UiRect(3.25f, 0f, 4f, 4f).toScissorBounds(3f, 2f)
        assertEquals(left.x + left.width, right.x)
        assertEquals(ScissorBounds(10, 0, 0, 8), UiRect(3.25f, 0f, 0.1f, 4f).toScissorBounds(3f, 2f))
    }
}
