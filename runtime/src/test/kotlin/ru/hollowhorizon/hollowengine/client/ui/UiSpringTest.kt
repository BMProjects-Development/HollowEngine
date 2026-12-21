package ru.hollowhorizon.hollowengine.client.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UiSpringTest {
    @Test
    fun `zoom converges without alternating direction at low frame rates`() {
        val zoom = SpringZoom(4.25f, 0.05f, 64f, ModelZoomPerNotch)
        zoom.advance(1L)
        zoom.scroll(-1f)
        repeat(30) {
            val previous = zoom.value
            zoom.advance(1L + (it + 1) * 50_000_000L)
            assertTrue(zoom.value >= previous)
        }
        assertEquals(4.25f / ModelZoomPerNotch, zoom.value, 0.0001f)
    }
}
