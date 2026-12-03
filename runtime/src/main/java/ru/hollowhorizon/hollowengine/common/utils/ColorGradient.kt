package ru.hollowhorizon.hollowengine.common.utils

import kotlinx.serialization.Serializable

/**
 * Samples sorted gradient stops at normalized [position] (`0..1`) via linear interpolation.
 */
inline fun <S, C> sampleGradientStops(
    stops: List<S>,
    position: Float,
    fallback: C,
    offsetOf: (S) -> Float,
    colorOf: (S) -> C,
    interpolate: (C, C, Float) -> C,
): C {
    if (stops.isEmpty()) return fallback
    val first = stops.first()
    if (stops.size == 1 || position <= offsetOf(first)) return colorOf(first)
    val last = stops.last()
    if (position >= offsetOf(last)) return colorOf(last)

    var index = 0
    while (index < stops.lastIndex && offsetOf(stops[index + 1]) <= position) index++
    val start = stops[index]
    val end = stops[index + 1]
    val startOffset = offsetOf(start)
    val span = offsetOf(end) - startOffset
    if (span <= 1.0e-5f) return colorOf(end)

    return interpolate(colorOf(start), colorOf(end), (position - startOffset) / span)
}

@Serializable
data class ColorGradientStop(val position: Float = 0f, val color: Color = Color.WHITE)

/** Color ramp over a normalized axis. Stops are kept sorted by the editor and sampled linearly. */
@Serializable
data class ColorGradient(val stops: List<ColorGradientStop> = emptyList()) {
    fun colorAt(position: Float, fallback: Color = Color.WHITE): Color =
        sampleGradientStops(stops, position, fallback, ColorGradientStop::position, ColorGradientStop::color) { a, b, t ->
            Color(
                a.r + (b.r - a.r) * t,
                a.g + (b.g - a.g) * t,
                a.b + (b.b - a.b) * t,
                a.a + (b.a - a.a) * t,
            )
        }

    /** Zero-allocation sampling into [out] for hot particle/VFX loops. */
    fun colorAt(position: Float, out: MutableColor, fallback: Color = Color.WHITE): MutableColor {
        if (stops.isEmpty()) return out.set(fallback)
        val first = stops.first()
        if (stops.size == 1 || position <= first.position) return out.set(first.color)
        val last = stops.last()
        if (position >= last.position) return out.set(last.color)

        var index = 0
        while (index < stops.lastIndex && stops[index + 1].position <= position) index++
        val start = stops[index]
        val end = stops[index + 1]
        val span = end.position - start.position
        if (span <= 1.0e-5f) return out.set(end.color)

        return start.color.mix(end.color, (position - start.position) / span, out)
    }

    companion object {
        fun fade(color: Color = Color.WHITE) = ColorGradient(
            listOf(
                ColorGradientStop(0f, color),
                ColorGradientStop(1f, color.copy(a = 0f)),
            )
        )
    }
}
