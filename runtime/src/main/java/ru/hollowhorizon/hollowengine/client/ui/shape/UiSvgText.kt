package ru.hollowhorizon.hollowengine.client.ui.shape

import org.w3c.dom.Element
import org.w3c.dom.Node
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.render.MaxImageBytes
import ru.hollowhorizon.hollowengine.client.utils.font.TtfFace
import java.awt.Font
import java.awt.font.FontRenderContext
import java.nio.ByteBuffer
import java.util.Base64

internal fun svgTextLength(value: String, em: Float, reference: Float): Float? {
    val length = parseSvgLength(value.trim(), reference)?.takeIf(Float::isFinite) ?: return null
    return if (value.trimEnd().endsWith("em")) length * em else length
}

internal class SvgTextLayout(
    private val root: Element,
    private val viewBox: UiRect,
    private val rules: List<SvgCssRule>,
) : AutoCloseable {
    private val fonts = mutableMapOf<String, TtfFace>()
    private var loaded = false

    private class Run(val path: UiPath, val style: UiSvgStyle, val x: Float, val y: Float)
    private class Glyphs(val path: UiPath, val width: Float)

    fun layout(element: Element, style: UiSvgStyle): List<Pair<UiPath, UiSvgStyle>> {
        if (!loaded) loadFaces()
        val runs = mutableListOf<Run>()
        val x = element.svgLength("x", viewBox.width) ?: 0f
        val y = element.svgLength("y", viewBox.height) ?: 0f
        var px = 0f
        var py = 0f
        fun collect(parent: Element, current: UiSvgStyle) {
            if (parent !== element) {
                parent.svgLength("x", viewBox.width)?.let { px = it - x }
                parent.svgLength("y", viewBox.height)?.let { py = it - y }
            }
            px += svgTextLength(parent.getAttribute("dx"), current.fontSize, viewBox.width) ?: 0f
            py += svgTextLength(parent.getAttribute("dy"), current.fontSize, viewBox.height) ?: 0f
            var child = parent.firstChild
            while (child != null) {
                when {
                    child is Element && child.svgName() == "tspan" -> collect(child, child.resolveSvgStyle(current, rules))
                    child.nodeType == Node.TEXT_NODE || child.nodeType == Node.CDATA_SECTION_NODE -> {
                        val value = child.nodeValue.replace(whitespace, " ")
                        if (value.isNotBlank() || value == " ") {
                            val glyphs = embedded(value, current) ?: system(value, current)
                            runs += Run(glyphs.path, current, px, py)
                            px += glyphs.width
                        }
                    }
                }
                child = child.nextSibling
            }
        }
        collect(element, style)
        val width = svgTextLength(element.getAttribute("textLength"), style.fontSize, viewBox.width) ?: px
        val scale = if (px > 0f && width > 0f) width / px else 1f
        val anchor = when (style.textAnchor) {
            UiSvgTextAnchor.START -> 0f
            UiSvgTextAnchor.MIDDLE -> width / 2f
            UiSvgTextAnchor.END -> width
        }
        return runs.map { run ->
            run.path.transformed(scale, 1f, x - anchor + run.x * scale, y + run.y) to run.style
        }
    }

    private fun system(text: String, style: UiSvgStyle): Glyphs {
        val flags = (if (style.bold) Font.BOLD else 0) or (if (style.italic) Font.ITALIC else 0)
        val font = resolveSvgTextFont(style.fontFamily, style.fontSize).deriveFont(flags, style.fontSize)
        val vector = font.createGlyphVector(fontContext, text)
        if (style.letterSpacing != 0f) for (index in 1..vector.numGlyphs) {
            val position = vector.getGlyphPosition(index)
            position.setLocation(position.x + style.letterSpacing * index, position.y)
            vector.setGlyphPosition(index, position)
        }
        return Glyphs(vector.outline.toUiPath(), vector.getGlyphPosition(vector.numGlyphs).x.toFloat())
    }

    private fun embedded(text: String, style: UiSvgStyle): Glyphs? {
        val face = fonts[style.fontFamily.familyName()] ?: return null
        val scale = style.fontSize / face.unitsPerEm
        val builder = UiPathBuilder()
        var offset = 0f
        var index = 0
        while (index < text.length) {
            val point = text.codePointAt(index)
            val glyph = face.loadGlyph(point, style.fontSize) ?: return null
            for (contour in glyph.shape.contours) {
                val start = contour.edges.firstOrNull()?.points ?: continue
                builder.moveTo(offset + start[0] * scale, -start[1] * scale)
                for (edge in contour.edges) {
                    val coords = edge.points
                    for (i in 2 until coords.size step 2) builder.lineTo(offset + coords[i] * scale, -coords[i + 1] * scale)
                }
                builder.close()
            }
            offset += glyph.advance * style.fontSize + style.letterSpacing
            index += Character.charCount(point)
        }
        return Glyphs(builder.build(), offset)
    }

    private fun loadFaces() {
        loaded = true
        var remaining = MaxImageBytes
        val styles = root.getElementsByTagName("style")
        for (i in 0 until styles.length) {
            for (match in faceRule.findAll(styles.item(i).textContent.orEmpty())) {
                val rule = match.groupValues[1]
                val family = familyRule.find(rule)?.groupValues?.get(1)?.familyName() ?: continue
                if (family in fonts) continue
                val data = embeddedFont.find(rule)?.groupValues?.get(1) ?: continue
                val bytes = runCatching { Base64.getDecoder().decode(data) }.getOrNull() ?: continue
                if (bytes.size < 20) continue
                val size = when (bytes.decodeToString(0, 4)) {
                    "wOFF" -> ByteBuffer.wrap(bytes).getInt(16)
                    "OTTO", "true", "\u0000\u0001\u0000\u0000" -> bytes.size
                    else -> continue
                }
                if (size !in 1..remaining) continue
                remaining -= size
                fonts[family] = runCatching { TtfFace.open(bytes) }.getOrNull() ?: continue
            }
        }
    }

    override fun close() = fonts.values.forEach(TtfFace::close)

    private fun String.familyName() = substringBefore(',').trim().trim('"', '\'').lowercase()

    private companion object {
        val whitespace = Regex("""\s+""")
        val fontContext = FontRenderContext(null, true, true)
        val faceRule = Regex("""@font-face\s*\{([^{}]*)}""", RegexOption.IGNORE_CASE)
        val familyRule = Regex("""(?:^|;)\s*font-family\s*:\s*([^;]+)""", RegexOption.IGNORE_CASE)
        val embeddedFont = Regex(
            """url\(\s*["']?data:(?:application/(?:font-woff|x-font-ttf)|font/(?:woff|ttf|otf))(?:;charset=[\w-]+)?;base64,([A-Za-z0-9+/=]+)""",
            RegexOption.IGNORE_CASE,
        )
    }
}
