package ru.hollowhorizon.hollowengine.addons.mcp.client

import java.awt.image.BufferedImage
import kotlin.test.*

class FramePixelsTest {
    @Test
    fun `a bottom-up framebuffer becomes an upright RGB image`() {
        val input = BufferedImage(4, 2, BufferedImage.TYPE_INT_RGB)
        input.setRGB(1, 0, 0x112233)
        input.setRGB(1, 1, 0x554433)
        val image = FramePixels(input).image(10)
        assertEquals(0x554433, image.getRGB(1, 0) and 0xffffff)
        assertEquals(0x112233, image.getRGB(1, 1) and 0xffffff)
        assertEquals(1, FramePixels(input).image(2).height)
    }

    @Test
    fun `crop bounds reject overflow and accept the final pixel`() {
        PixelRegion.parse("7, 4, 1, 1").checkBounds(8, 5)
        for (crop in listOf("0,0,9,5", "1,1,0,3", "-1,1,3,2", "2147483647,0,1,1")) {
            assertFailsWith<IllegalArgumentException> { PixelRegion.parse(crop).checkBounds(8, 5) }
        }
    }
}
