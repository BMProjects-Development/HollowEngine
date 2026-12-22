package ru.hollowhorizon.hollowengine.addons.mcp.client

import org.lwjgl.opengl.GL33C.*
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.math.roundToInt

internal data class PixelRegion(val x: Int, val y: Int, val width: Int, val height: Int) {
    fun checkBounds(w: Int, h: Int) {
        require(x >= 0 && y >= 0 && width > 0 && height > 0 && x <= w - width && y <= h - height) {
            "Region $this exceeds the ${w}x$h image"
        }
    }

    companion object {
        fun parse(text: String): PixelRegion {
            val values = text.split(',').map { requireNotNull(it.trim().toIntOrNull()) { "Expected x,y,width,height in pixels" } }
            require(values.size == 4) { "Expected x,y,width,height in pixels" }
            return PixelRegion(values[0], values[1], values[2], values[3])
        }
    }
}

/** Read the selected framebuffer on the render thread. Pixel rows are still in OpenGL order. */
internal class FramePixels(private val pixels: BufferedImage) {
    val width get() = pixels.width
    val height get() = pixels.height

    fun image(maxWidth: Int): BufferedImage {
        val w = minOf(width, maxWidth)
        val h = (height * (w.toDouble() / width)).roundToInt().coerceAtLeast(1)
        val output = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val graphics = output.createGraphics()
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            graphics.drawImage(pixels, 0, h, w, -h, null)
        } finally {
            graphics.dispose()
        }
        return output
    }

    companion object {
        fun read(framebuffer: Int, width: Int, height: Int, region: PixelRegion? = null): FramePixels {
            val area = region ?: PixelRegion(0, 0, width, height)
            area.checkBounds(width, height)
            val image = BufferedImage(area.width, area.height, BufferedImage.TYPE_INT_RGB)
            val oldRead = glGetInteger(GL_READ_FRAMEBUFFER_BINDING)
            val packBuffer = glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING)
            val pack = intArrayOf(GL_PACK_ROW_LENGTH, GL_PACK_SKIP_ROWS, GL_PACK_SKIP_PIXELS, GL_PACK_ALIGNMENT)
            val saved = pack.map(::glGetInteger)
            glBindFramebuffer(GL_READ_FRAMEBUFFER, framebuffer)
            val readBuffer = glGetInteger(GL_READ_BUFFER)
            try {
                glBindBuffer(GL_PIXEL_PACK_BUFFER, 0)
                glReadBuffer(if (framebuffer == 0) GL_BACK else GL_COLOR_ATTACHMENT0)
                pack.forEach { glPixelStorei(it, if (it == GL_PACK_ALIGNMENT) 4 else 0) }
                glReadPixels(area.x, height - area.y - area.height, area.width, area.height,
                    GL_BGRA, GL_UNSIGNED_INT_8_8_8_8_REV, (image.raster.dataBuffer as DataBufferInt).data)
            } finally {
                pack.forEachIndexed { index, key -> glPixelStorei(key, saved[index]) }
                glBindBuffer(GL_PIXEL_PACK_BUFFER, packBuffer)
                glReadBuffer(readBuffer)
                glBindFramebuffer(GL_READ_FRAMEBUFFER, oldRead)
            }
            return FramePixels(image)
        }
    }
}

internal fun BufferedImage.png() = ByteArrayOutputStream().use { out ->
    check(ImageIO.write(this, "png", out))
    out.toByteArray()
}
