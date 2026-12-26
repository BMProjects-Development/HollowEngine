package ru.hollowhorizon.hollowengine.client.ui.render

import com.mojang.blaze3d.platform.NativeImage
import com.twelvemonkeys.imageio.plugins.webp.WebPImageReaderSpi
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream

internal const val MaxImageBytes = 8 * 1024 * 1024
internal const val MaxImagePixels = 8_388_608
internal const val MaxImageSide = 8192

/** Each document and its embedded bitmaps share a pixel budget. */
internal class UiBitmapDecoder {
    private var remaining = MaxImagePixels

    fun decode(bytes: ByteArray): BufferedImage? {
        if (bytes.size !in 1..MaxImageBytes) return null
        MemoryCacheImageInputStream(bytes.inputStream()).use { input ->
            val webp = WebPImageReaderSpi()
            val reader = if (webp.canDecodeInput(input)) webp.createReaderInstance()
                else ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return null
            try {
                reader.setInput(input, true, true)
                val width = reader.getWidth(0)
                val height = reader.getHeight(0)
                if (width !in 1..MaxImageSide || height !in 1..MaxImageSide || width * height > remaining) return null
                remaining -= width * height
                return reader.read(0)
            } finally {
                reader.dispose()
            }
        }
    }
}

internal inline fun BufferedImage.toNativeImage(checkActive: () -> Unit = {}): NativeImage {
    val pixels = NativeImage(width, height, false)
    try {
        val row = IntArray(width)
        for (y in 0 until height) {
            checkActive()
            getRGB(0, y, width, 1, row, 0, width)
            for (x in row.indices) {
                val argb = row[x]
                pixels.setPixelRGBA(x, y, (argb and 0xff00ff00.toInt()) or
                    ((argb and 255) shl 16) or ((argb shr 16) and 255))
            }
        }
        return pixels
    } catch (error: Throwable) {
        pixels.close()
        throw error
    }
}
