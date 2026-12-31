package ru.hollowhorizon.hollowengine.client.ui.render

import com.mojang.blaze3d.platform.NativeImage
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.ui.resolve
import ru.hollowhorizon.hollowengine.client.ui.shape.*
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import java.awt.AlphaComposite
import java.awt.Color
import java.awt.RenderingHints
import java.awt.TexturePaint
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.awt.image.ConvolveOp
import java.awt.image.Kernel
import kotlin.math.*

/** Texture-only consumers such as masks and nine-slice backgrounds use the same paths as drawSvg. */
internal object UiSvgRasterizer {
    fun intrinsicSize(location: ResourceLocation): Pair<Float, Float> =
        UiSvgResourceLoader.load(location).let { it.intrinsicWidth to it.intrinsicHeight }

    fun rasterize(location: ResourceLocation, width: Int, height: Int): NativeImage =
        render(UiSvgResourceLoader.load(location), width, height).toNativeImage()

    fun render(document: UiSvgPathDocument, width: Int, height: Int): BufferedImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB_PRE)
        val box = document.viewBox
        val sx = width / box.width
        val sy = height / box.height
        val scale = max(sx, sy)
        fun draw(element: UiSvgPathElement, paint: UiPaint, dx: Float, dy: Float, sigma: Float) {
            val layer = if (sigma > 0f) BufferedImage(width, height, image.type) else image
            val g = layer.createGraphics()
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
                g.scale(sx.toDouble(), sy.toDouble())
                g.translate((dx - box.x).toDouble(), (dy - box.y).toDouble())
                val bitmap = element.bitmap
                if (bitmap != null) {
                    val bounds = bitmap.bounds
                    g.composite = AlphaComposite.SrcOver.derive(element.style.opacity)
                    g.translate(bounds.x.toDouble(), bounds.y.toDouble())
                    g.scale(bounds.width.toDouble() / bitmap.pixels.width, bounds.height.toDouble() / bitmap.pixels.height)
                    g.drawImage(bitmap.pixels, 0, 0, null)
                } else {
                    g.paint = when (paint) {
                        is UiPaint.Color -> Color(paint.color.toArgb(), true)
                        else -> {
                            val sample = paint.resolve().localColorAt(box.width, box.height, 1f) ?: return
                            val gradient = BufferedImage(width, height, image.type)
                            for (y in 0 until height) for (x in 0 until width) {
                                gradient.setRGB(x, y, sample((x + 0.5f) / sx, (y + 0.5f) / sy).toArgb())
                            }
                            TexturePaint(gradient, Rectangle2D.Float(box.x, box.y, box.width, box.height))
                        }
                    }
                    g.fill(element.path.toAwtPath())
                }
            } finally {
                g.dispose()
            }
            if (layer !== image) {
                val target = image.createGraphics()
                try {
                    target.drawImage(blur(layer, sigma * scale), 0, 0, null)
                } finally {
                    target.dispose()
                }
            }
        }
        for (element in document.elements) for (effect in element.filterEffects) {
            if (effect is UiSvgFilterEffect.DropShadow) {
                draw(element, UiPaint.Color(effect.color), effect.offsetX, effect.offsetY, effect.standardDeviation)
            }
        }
        for (element in document.elements) {
            val blur = element.filterEffects.filterIsInstance<UiSvgFilterEffect.GaussianBlur>()
                .maxOfOrNull { it.standardDeviation } ?: 0f
            draw(element, element.paint, 0f, 0f, blur)
        }
        return image
    }

    private fun blur(input: BufferedImage, sigma: Float): BufferedImage {
        val radius = ceil(3 * sigma).toInt().coerceIn(1, max(input.width, input.height))
        val kernel = FloatArray(radius * 2 + 1) { exp(-(it - radius).toFloat().pow(2) / (2 * sigma * sigma)) }
        val sum = kernel.sum()
        for (i in kernel.indices) kernel[i] /= sum
        val horizontal = ConvolveOp(Kernel(kernel.size, 1, kernel)).filter(input, null)
        return ConvolveOp(Kernel(1, kernel.size, kernel)).filter(horizontal, null)
    }
}

/** Render-thread cache of decoded image elements. Vector paths never allocate textures here. */
internal class UiSvgBitmapCache {
    private val textures = LinkedHashMap<UiSvgBitmap, DynamicTexture>(16, 0.75f, true)
    private var pixels = 0

    fun texture(bitmap: UiSvgBitmap): Int {
        textures[bitmap]?.let { return it.id }
        val size = bitmap.pixels.width * bitmap.pixels.height
        val iterator = textures.iterator()
        while (pixels + size > MaxImagePixels && iterator.hasNext()) {
            val (old, texture) = iterator.next()
            pixels -= old.pixels.width * old.pixels.height
            texture.close()
            iterator.remove()
        }
        val texture = DynamicTexture(bitmap.pixels.toNativeImage())
        texture.setFilter(true, false)
        textures[bitmap] = texture
        pixels += size
        return texture.id
    }

    fun clear() {
        textures.values.forEach(DynamicTexture::close)
        textures.clear()
        pixels = 0
    }
}
