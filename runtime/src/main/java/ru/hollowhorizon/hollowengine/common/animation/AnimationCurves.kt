package ru.hollowhorizon.hollowengine.common.animation

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlin.math.abs

@Serializable
enum class CurveHandleMode { AUTO, MIRRORED, ALIGNED, FREE }

/** How the segment starting at a key reaches the next one. */
@Serializable
enum class CurveInterpolation {
    /** Holds the value until the next key, then jumps (step interpolation). */
    CONSTANT,

    /** A straight line, no handles involved (linear interpolation). */
    LINEAR,

    /** Follows the cubic spline described by the two keys' facing handles. */
    BEZIER,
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
    val handles: CurveHandleMode = CurveHandleMode.FREE,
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
            CurveInterpolation.BEZIER -> sampleBezierSegment(
                startTime = start.time,
                startValue = start.value,
                outTime = start.outTime,
                outValue = start.outValue,
                endTime = end.time,
                endValue = end.value,
                inTime = end.inTime,
                inValue = end.inValue,
                time = time,
            )
        }
    }

    companion object {
        private const val EPSILON = 1.0e-5f
        private const val NEWTON_STEPS = 8
        private const val BISECTION_STEPS = 24

        internal fun tangentScale(span: Float, outLength: Float, inLength: Float): Float {
            val total = outLength + inLength
            return if (total > span) span / total else 1f
        }

        /** Samples one cubic Bezier segment defined by key times, values, and curve-space tangent offsets. */
        fun sampleBezierSegment(
            startTime: Float,
            startValue: Float,
            outTime: Float,
            outValue: Float,
            endTime: Float,
            endValue: Float,
            inTime: Float,
            inValue: Float,
            time: Float,
        ): Float {
            val span = endTime - startTime
            if (span <= EPSILON) return endValue
            if (time <= startTime) return startValue
            if (time >= endTime) return endValue
            if (startValue == endValue && outValue == 0f && inValue == 0f) return startValue

            val outLength = outTime.coerceAtLeast(0f)
            val inLength = (-inTime).coerceAtLeast(0f)
            val scale = tangentScale(span, outLength, inLength)

            val p1 = startValue + outValue * scale
            val p2 = endValue + inValue * scale
            val x1 = startTime + outLength * scale
            val x2 = endTime - inLength * scale

            return cubic(startValue, p1, p2, endValue, solveForTime(startTime, x1, x2, endTime, time))
        }

        private fun solveForTime(x0: Float, x1: Float, x2: Float, x3: Float, time: Float): Float {
            var s = ((time - x0) / (x3 - x0)).coerceIn(0f, 1f)
            repeat(NEWTON_STEPS) {
                val error = cubic(x0, x1, x2, x3, s) - time
                if (abs(error) <= EPSILON) return s
                val slope = cubicSlope(x0, x1, x2, x3, s)
                if (abs(slope) <= EPSILON) return@repeat
                s = (s - error / slope).coerceIn(0f, 1f)
            }
            if (abs(cubic(x0, x1, x2, x3, s) - time) <= EPSILON) return s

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

        private fun cubicSlope(a: Float, b: Float, c: Float, d: Float, s: Float): Float {
            val inverse = 1f - s
            return 3f * inverse * inverse * (b - a) + 6f * inverse * s * (c - b) + 3f * s * s * (d - c)
        }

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
    @Transient internal val influence: Float = 1f,
    /** Replaces key sampling while set. Removing the expression reveals the original keys. */
    val expression: String = "",
) {
    val hasSource get() = keys.isNotEmpty() || expression.isNotBlank()
    internal val formula by lazy { ChannelFormula(expression) }
}
