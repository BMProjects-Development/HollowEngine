package ru.hollowhorizon.hollowengine.common.animation

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.common.utils.Color
import kotlin.math.abs

/** How the segment starting at a key reaches the next one; mirrors the timeline editor modes. */
@Serializable
enum class CurveInterpolation {
    CONSTANT, LINEAR, BEZIER,
}

/**
 * One key of an [AnimCurve]. Tangents are handle offsets in curve space, time and value, exactly as
 * the timeline editor stores them.
 */
@Serializable
data class CurveKey(
    val time: Float = 0f,
    val value: Float = 0f,
    val interpolation: CurveInterpolation = CurveInterpolation.BEZIER,
    @SerialName("in_time") val inTime: Float = 0f,
    @SerialName("in_value") val inValue: Float = 0f,
    @SerialName("out_time") val outTime: Float = 0f,
    @SerialName("out_value") val outValue: Float = 0f,
)

/**
 * A sampled curve over time or another scalar axis.
 */
@Serializable
data class AnimCurve(val keys: List<CurveKey> = emptyList()) {
    /** The value at [time]; flat before the first key and after the last, [fallback] when empty. */
    fun valueAt(time: Float, fallback: Float = 0f): Float = valueAt(time, fallback, stepped = false)

    internal fun valueAt(time: Float, fallback: Float, stepped: Boolean): Float {
        if (keys.isEmpty()) return fallback
        val first = keys.first()
        if (keys.size == 1 || time <= first.time) return first.value
        val last = keys.last()
        if (time >= last.time) return last.value

        var index = 0
        while (index < keys.lastIndex && keys[index + 1].time <= time) index++
        val start = keys[index]
        if (stepped) return start.value
        val end = keys[index + 1]
        val span = end.time - start.time
        if (span <= EPSILON) return end.value

        return when (start.interpolation) {
            CurveInterpolation.CONSTANT -> start.value
            CurveInterpolation.LINEAR -> start.value + (end.value - start.value) * ((time - start.time) / span)
            CurveInterpolation.BEZIER -> bezier(start, end, span, time)
        }
    }

    private fun bezier(start: CurveKey, end: CurveKey, span: Float, time: Float): Float {
        val outLength = start.outTime.coerceAtLeast(0f)
        val inLength = (-end.inTime).coerceAtLeast(0f)
        val total = outLength + inLength
        val scale = if (total > span) span / total else 1f

        val p1 = start.value + start.outValue * scale
        val p2 = end.value + end.inValue * scale
        val x1 = start.time + outLength * scale
        val x2 = end.time - inLength * scale

        return cubic(start.value, p1, p2, end.value, solve(start.time, x1, x2, end.time, time))
    }

    private fun solve(x0: Float, x1: Float, x2: Float, x3: Float, time: Float): Float {
        var s = ((time - x0) / (x3 - x0)).coerceIn(0f, 1f)
        repeat(NEWTON_STEPS) {
            val error = cubic(x0, x1, x2, x3, s) - time
            if (abs(error) <= EPSILON) return s
            val slope = slope(x0, x1, x2, x3, s)
            if (abs(slope) <= EPSILON) return@repeat
            s = (s - error / slope).coerceIn(0f, 1f)
        }
        var low = 0f
        var high = 1f
        repeat(BISECTION_STEPS) {
            s = (low + high) * 0.5f
            if (cubic(x0, x1, x2, x3, s) < time) low = s else high = s
        }
        return s
    }

    private fun cubic(a: Float, b: Float, c: Float, d: Float, s: Float): Float {
        val inverse = 1f - s
        return inverse * inverse * inverse * a + 3f * inverse * inverse * s * b + 3f * inverse * s * s * c + s * s * s * d
    }

    private fun slope(a: Float, b: Float, c: Float, d: Float, s: Float): Float {
        val inverse = 1f - s
        return 3f * inverse * inverse * (b - a) + 6f * inverse * s * (c - b) + 3f * s * s * (d - c)
    }

    companion object {
        private const val EPSILON = 1.0e-5f
        private const val NEWTON_STEPS = 8
        private const val BISECTION_STEPS = 24

        /** A curve that holds [value] for its whole span. */
        fun flat(value: Float): AnimCurve = AnimCurve(listOf(CurveKey(0f, value), CurveKey(1f, value)))

        fun ramp(from: Float, to: Float): AnimCurve = AnimCurve(listOf(CurveKey(0f, from), CurveKey(1f, to)))
    }
}

/** One channel of a keyed property track. */
@Serializable
data class TrackCurve(
    val channel: Int = 0,
    val visible: Boolean = true,
    val keys: List<CurveKey> = emptyList(),
)

/** A color as serialized in curves, gradients, and VFX data. */
@Serializable
data class Rgba(val r: Float = 1f, val g: Float = 1f, val b: Float = 1f, val a: Float = 1f) {
    companion object {
        val WHITE = Rgba()

        fun of(color: Color) = Rgba(color.r, color.g, color.b, color.a)
    }
}

@Serializable
data class ColorGradientStop(val position: Float = 0f, val color: Rgba = Rgba.WHITE)

/** Color over a normalized axis. Stops are kept sorted by the editor and sampled linearly. */
@Serializable
data class ColorGradient(val stops: List<ColorGradientStop> = emptyList()) {
    fun colorAt(position: Float, fallback: Rgba = Rgba.WHITE): Rgba {
        if (stops.isEmpty()) return fallback
        val first = stops.first()
        if (stops.size == 1 || position <= first.position) return first.color
        val last = stops.last()
        if (position >= last.position) return last.color

        var index = 0
        while (index < stops.lastIndex && stops[index + 1].position <= position) index++
        val start = stops[index]
        val end = stops[index + 1]
        val span = end.position - start.position
        if (span <= 1.0e-5f) return end.color

        val t = (position - start.position) / span
        return Rgba(
            start.color.r + (end.color.r - start.color.r) * t,
            start.color.g + (end.color.g - start.color.g) * t,
            start.color.b + (end.color.b - start.color.b) * t,
            start.color.a + (end.color.a - start.color.a) * t,
        )
    }

    companion object {
        fun fade(color: Rgba = Rgba.WHITE) = ColorGradient(
            listOf(
                ColorGradientStop(0f, color),
                ColorGradientStop(1f, color.copy(a = 0f)),
            )
        )
    }
}
