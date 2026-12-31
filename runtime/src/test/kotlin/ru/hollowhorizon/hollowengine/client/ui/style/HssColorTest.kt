package ru.hollowhorizon.hollowengine.client.ui.style

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class HssColorTest {
    @Test
    fun `short hex duplicates each digit including the trailing alpha`() {
        assertEquals(parseColor("#AA11CC"), parseColor("#a1C"))
        assertEquals(parseColor("#AA11CC33"), parseColor("#a1C3"))
        for (invalid in listOf("#12", "#12x", "#12345", "#1234567", "#123456789")) {
            assertFailsWith<IllegalArgumentException>(invalid) { parseColor(invalid) }
        }
    }

    @Test
    fun `over is a color in shadows and at the start of radial gradients`() {
        val expression = "over(#f008, #00f)"
        val shadow = parseShadows("0 1px 3px $expression").single()
        assertEquals(0f, shadow.spread)
        assertEquals(0xFF880077.toInt(), shadow.color.toArgb())
        val paint = assertIs<UiPaint.RadialGradient>(parsePaint("radial-gradient($expression 0%, #0000 100%)"))
        assertEquals(shadow.color, paint.gradient.stops.first().color)
        assertEquals(0f, paint.gradient.stops.last().color.a)
    }
}
