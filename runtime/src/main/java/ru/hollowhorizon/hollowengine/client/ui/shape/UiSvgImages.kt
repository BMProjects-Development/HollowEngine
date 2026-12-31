package ru.hollowhorizon.hollowengine.client.ui.shape

import net.minecraft.resources.ResourceLocation
import org.w3c.dom.Element
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.render.MaxImageBytes
import ru.hollowhorizon.hollowengine.client.ui.render.MaxImageSide
import ru.hollowhorizon.hollowengine.client.ui.render.UiBitmapDecoder
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import java.awt.AlphaComposite
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.net.URI
import java.util.Base64
import kotlin.math.*

internal const val MaxSvgDepth = 8

internal class SvgImageData(val bytes: ByteArray, val svg: Boolean, val location: ResourceLocation? = null)

/** Standalone documents can only embed their own data. Pack documents may resolve relative assets. */
internal class SvgResources {
    val bitmaps = UiBitmapDecoder()
    private var remainingBytes = MaxImageBytes
    private var remainingElements = 16_384

    fun visit() {
        require(--remainingElements >= 0) { "Too many SVG elements or references" }
    }

    fun image(href: String, base: ResourceLocation?, depth: Int): SvgImageData? {
        if (depth >= MaxSvgDepth || href.isBlank() || remainingBytes <= 0) return null
        val data = when {
            href.startsWith("data:", true) -> {
                val parts = href.substringBefore(',').substringAfter(':').split(';')
                val type = parts.first().lowercase()
                if (!type.startsWith("image/")) return null
                val payload = href.substringAfter(',', "")
                val bytes = runCatching {
                    if (parts.last().equals("base64", true)) Base64.getDecoder().decode(payload)
                    else URI.create(href).schemeSpecificPart.substringAfter(',').toByteArray()
                }.getOrNull() ?: return null
                SvgImageData(bytes, type == "image/svg+xml")
            }
            base != null -> {
                val directory = base.path.substringBeforeLast('/', "")
                val name = if (':' in href) href else base.namespace + ":" +
                    (if (directory.isBlank()) href else "$directory/$href")
                val id = ResourceLocation.tryParse(name) ?: return null
                if (".." in id.path.split('/') || id.path.startsWith('/')) return null
                val bytes = EngineAssets.open(id, LogicalSide.CLIENT)?.use { it.readNBytes(remainingBytes + 1) } ?: return null
                SvgImageData(bytes, id.path.endsWith(".svg"), id)
            }
            else -> return null
        }
        if (data.bytes.size !in 1..remainingBytes) return null
        remainingBytes -= data.bytes.size
        return data
    }
}

internal fun Element.imageTransform(x: Float, y: Float, width: Float, height: Float, w: Float, h: Float): UiSvgTransform {
    val aspect = getAttribute("preserveAspectRatio").ifEmpty { "xMidYMid meet" }
    val sx = width / w
    val sy = height / h
    if (aspect == "none") return UiSvgTransform.translation(x, y) * UiSvgTransform.scale(sx, sy)
    val scale = if ("slice" in aspect) max(sx, sy) else min(sx, sy)
    fun factor(axis: String) = when {
        axis + "Min" in aspect -> 0f
        axis + "Max" in aspect -> 1f
        else -> 0.5f
    }
    return UiSvgTransform.translation(x + (width - w * scale) * factor("x"), y + (height - h * scale) * factor("Y")) *
        UiSvgTransform.scale(scale, scale)
}

internal fun UiPaint.withSvgOpacity(alpha: Float): UiPaint {
    if (alpha >= 1f) return this
    val factor = alpha.coerceAtLeast(0f)
    return when (this) {
        is UiPaint.Color -> UiPaint.Color(color.mulAlpha(factor))
        is UiPaint.LinearGradient -> copy(stops = stops.map { it.copy(color = it.color.mulAlpha(factor)) })
        is UiPaint.RadialGradient -> copy(gradient.copy(stops = gradient.stops.map { it.copy(color = it.color.mulAlpha(factor)) }))
        else -> this
    }
}

/** Only the embedded bitmap is sampled. Its surrounding vector geometry stays resolution independent. */
class UiSvgBitmap private constructor(val bounds: UiRect, internal val pixels: BufferedImage) {
    internal companion object {
        fun create(input: BufferedImage, transform: UiSvgTransform, clip: UiPath): UiSvgBitmap? {
            val rect = clip.bounds() ?: return null
            if (rect.width <= 0f || rect.height <= 0f) return null
            val density = sqrt(input.width.toDouble() * input.height / (rect.width * rect.height))
            val w = ceil(rect.width * density).toInt().coerceIn(1, MaxImageSide)
            val h = ceil(rect.height * density).toInt().coerceIn(1, MaxImageSide)
            val image = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
            val graphics = image.createGraphics()
            try {
                graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
                graphics.scale(w / rect.width.toDouble(), h / rect.height.toDouble())
                graphics.translate(-rect.x.toDouble(), -rect.y.toDouble())
                graphics.color = Color.WHITE
                graphics.fill(clip.toAwtPath())
                graphics.composite = AlphaComposite.SrcIn
                val placement = with(transform) { AffineTransform(a, b, c, d, e, f) }
                graphics.drawImage(input, placement, null)
            } finally {
                graphics.dispose()
            }
            return UiSvgBitmap(rect, image)
        }
    }
}
