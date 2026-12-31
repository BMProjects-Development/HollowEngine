package ru.hollowhorizon.hollowengine.common.animation

import kotlin.math.sign

/** Tangent offsets in seconds and channel units. */
data class CurveTangents(val inTime: Float, val inValue: Float, val outTime: Float, val outValue: Float) {
    companion object {
        private const val SOLVE_EPSILON = 1e-5f

        fun automatic(
            previousTime: Float?,
            previousValue: Float?,
            time: Float,
            value: Float,
            nextTime: Float?,
            nextValue: Float?,
        ): CurveTangents {
            val backSpan = previousTime?.let { (time - it).coerceAtLeast(0f) }
            val frontSpan = nextTime?.let { (it - time).coerceAtLeast(0f) }
            val slope = if (previousTime != null && previousValue != null && nextTime != null && nextValue != null) {
                val rising = value - previousValue
                val falling = nextValue - value
                val span = nextTime - previousTime
                if (span <= SOLVE_EPSILON || rising == 0f || falling == 0f || sign(rising) != sign(falling)) 0f
                else (nextValue - previousValue) / span
            } else {
                0f
            }
            val inLength = (backSpan ?: frontSpan ?: 0f) / 3f
            val outLength = (frontSpan ?: backSpan ?: 0f) / 3f
            return CurveTangents(-inLength, -slope * inLength, outLength, slope * outLength)
        }
    }
}

data class AnimationCurvePreset(
    val id: String,
    val category: String,
    val name: String,
    val interpolation: CurveInterpolation = CurveInterpolation.BEZIER,
    val outX: Float = 0f,
    val outY: Float = 0f,
    val inX: Float = 1f,
    val inY: Float = 1f,
) {
    companion object {
        val all: List<AnimationCurvePreset> = listOf(
            AnimationCurvePreset("hold", "Basic", "Hold", CurveInterpolation.CONSTANT),
            AnimationCurvePreset("linear", "Basic", "Linear", CurveInterpolation.LINEAR),
            AnimationCurvePreset("smooth", "Basic", "Smooth", outX = 0.25f, outY = 0.1f, inX = 0.25f, inY = 1f),

            AnimationCurvePreset("sineIn", "Sine", "In", outX = 0.12f, outY = 0f, inX = 0.39f, inY = 0f),
            AnimationCurvePreset("sineOut", "Sine", "Out", outX = 0.61f, outY = 1f, inX = 0.88f, inY = 1f),
            AnimationCurvePreset("sineInOut", "Sine", "In Out", outX = 0.37f, outY = 0f, inX = 0.63f, inY = 1f),

            AnimationCurvePreset("quadIn", "Quad", "In", outX = 0.11f, outY = 0f, inX = 0.5f, inY = 0f),
            AnimationCurvePreset("quadOut", "Quad", "Out", outX = 0.5f, outY = 1f, inX = 0.89f, inY = 1f),
            AnimationCurvePreset("quadInOut", "Quad", "In Out", outX = 0.45f, outY = 0f, inX = 0.55f, inY = 1f),

            AnimationCurvePreset("cubicIn", "Cubic", "In", outX = 0.32f, outY = 0f, inX = 0.67f, inY = 0f),
            AnimationCurvePreset("cubicOut", "Cubic", "Out", outX = 0.33f, outY = 1f, inX = 0.68f, inY = 1f),
            AnimationCurvePreset("cubicInOut", "Cubic", "In Out", outX = 0.65f, outY = 0f, inX = 0.35f, inY = 1f),

            AnimationCurvePreset("quartIn", "Quart", "In", outX = 0.5f, outY = 0f, inX = 0.75f, inY = 0f),
            AnimationCurvePreset("quartOut", "Quart", "Out", outX = 0.25f, outY = 1f, inX = 0.5f, inY = 1f),
            AnimationCurvePreset("quartInOut", "Quart", "In Out", outX = 0.76f, outY = 0f, inX = 0.24f, inY = 1f),

            AnimationCurvePreset("quintIn", "Quint", "In", outX = 0.64f, outY = 0f, inX = 0.78f, inY = 0f),
            AnimationCurvePreset("quintOut", "Quint", "Out", outX = 0.22f, outY = 1f, inX = 0.36f, inY = 1f),
            AnimationCurvePreset("quintInOut", "Quint", "In Out", outX = 0.83f, outY = 0f, inX = 0.17f, inY = 1f),

            AnimationCurvePreset("expoIn", "Expo", "In", outX = 0.7f, outY = 0f, inX = 0.84f, inY = 0f),
            AnimationCurvePreset("expoOut", "Expo", "Out", outX = 0.16f, outY = 1f, inX = 0.3f, inY = 1f),
            AnimationCurvePreset("expoInOut", "Expo", "In Out", outX = 0.87f, outY = 0f, inX = 0.13f, inY = 1f),

            AnimationCurvePreset("circIn", "Circ", "In", outX = 0.55f, outY = 0f, inX = 1f, inY = 0.45f),
            AnimationCurvePreset("circOut", "Circ", "Out", outX = 0f, outY = 0.55f, inX = 0.45f, inY = 1f),
            AnimationCurvePreset("circInOut", "Circ", "In Out", outX = 0.85f, outY = 0f, inX = 0.15f, inY = 1f),

            AnimationCurvePreset("backIn", "Back", "In", outX = 0.36f, outY = 0f, inX = 0.66f, inY = -0.56f),
            AnimationCurvePreset("backOut", "Back", "Out", outX = 0.34f, outY = 1.56f, inX = 0.64f, inY = 1f),
            AnimationCurvePreset("backInOut", "Back", "In Out", outX = 0.68f, outY = -0.6f, inX = 0.32f, inY = 1.6f),
        )

        fun byId(id: String) = all.firstOrNull { it.id == id }
    }
}
