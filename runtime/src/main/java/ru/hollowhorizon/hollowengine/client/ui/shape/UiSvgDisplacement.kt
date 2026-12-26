package ru.hollowhorizon.hollowengine.client.ui.shape

import org.w3c.dom.Element
import ru.hollowhorizon.hollowengine.client.vfx.VfxNoise
import java.awt.geom.PathIterator
import kotlin.math.*

/** Sample turbulence on the outline so the displaced geometry can use the normal path renderer. */
internal fun UiPath.displacedBy(filter: String?, byId: (String) -> Element?): UiPath {
    val id = parseUrlReference(filter)?.removePrefix("#") ?: return this
    val primitives = byId(id)?.elementChildren() ?: return this
    val map = primitives.firstOrNull { it.svgName() == "fedisplacementmap" } ?: return this
    val noise = primitives.firstOrNull {
        it.svgName() == "feturbulence" && it.getAttribute("result") == map.getAttribute("in2")
    } ?: return this
    val scale = map.svgLength("scale")?.takeIf { it.isFinite() && it != 0f } ?: return this
    val frequencies = parseSvgNumbers(noise.getAttribute("baseFrequency"))
    val fx = frequencies.firstOrNull() ?: return this
    val fy = frequencies.getOrElse(1) { fx }
    val octaves = noise.getAttribute("numOctaves").toIntOrNull() ?: 1
    val seed = noise.getAttribute("seed").toIntOrNull() ?: 0
    val fractal = noise.getAttribute("type") == "fractalNoise"
    val xChannel = map.getAttribute("xChannelSelector").ifEmpty { "A" }.first().code
    val yChannel = map.getAttribute("yChannelSelector").ifEmpty { "A" }.first().code
    fun offset(x: Float, y: Float, channel: Int): Float {
        val n = VfxNoise.fractal(x * fx, y * fy, 0f, seed + channel, octaves)
        return if (fractal) n * scale * 0.5f else (abs(n) - 0.5f) * scale
    }

    val step = (0.25f / max(fx, fy)).coerceAtLeast(0.5f)
    val builder = UiPathBuilder()
    val iterator = toAwtPath().getPathIterator(null, 0.2)
    val coords = FloatArray(6)
    var x = 0f
    var y = 0f
    var startX = 0f
    var startY = 0f
    var points = 0
    while (!iterator.isDone) {
        val kind = iterator.currentSegment(coords)
        val tx = if (kind == PathIterator.SEG_CLOSE) startX else coords[0]
        val ty = if (kind == PathIterator.SEG_CLOSE) startY else coords[1]
        if (kind == PathIterator.SEG_MOVETO) {
            startX = tx
            startY = ty
            builder.moveTo(tx - offset(tx, ty, xChannel), ty - offset(tx, ty, yChannel))
        } else {
            val count = ceil(hypot(tx - x, ty - y) / step).toInt().coerceAtLeast(1)
            if (count > 65_536 - points) return this
            points += count
            for (i in 1..count) {
                val px = x + (tx - x) * i / count
                val py = y + (ty - y) * i / count
                builder.lineTo(px - offset(px, py, xChannel), py - offset(px, py, yChannel))
            }
            if (kind == PathIterator.SEG_CLOSE) builder.close()
        }
        x = tx
        y = ty
        iterator.next()
    }
    return builder.build()
}
