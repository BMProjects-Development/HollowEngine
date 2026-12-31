package ru.hollowhorizon.hollowengine.client.ui.ide.timeline

import ru.hollowhorizon.hollowengine.common.animation.AnimCurve
import ru.hollowhorizon.hollowengine.common.animation.AnimationCurvePreset
import ru.hollowhorizon.hollowengine.common.animation.CurveTangents
import ru.hollowhorizon.hollowengine.common.animation.CurveHandleMode
import ru.hollowhorizon.hollowengine.common.animation.CurveInterpolation
import kotlin.math.abs
import kotlin.math.sqrt

/** How a keyframe's two handles relate to each other while one of them is dragged. */
typealias HandleMode = CurveHandleMode

data class KeyTangent(val time: Float, val value: Float) {
    companion object {
        val ZERO = KeyTangent(0f, 0f)
    }
}

data class ChannelTangents(
    val incoming: KeyTangent = KeyTangent.ZERO,
    val outgoing: KeyTangent = KeyTangent.ZERO,
) {
    fun tangent(side: TangentSide): KeyTangent = when (side) {
        TangentSide.INCOMING -> incoming
        TangentSide.OUTGOING -> outgoing
    }
}

typealias CurvePreset = AnimationCurvePreset

object TimelineCurve {
    private const val SOLVE_EPSILON = 1e-5f

    fun sampleSegment(
        startTime: Float,
        startValue: Float,
        outgoing: KeyTangent,
        endTime: Float,
        endValue: Float,
        incoming: KeyTangent,
        time: Float,
    ): Float = AnimCurve.sampleBezierSegment(
        startTime = startTime,
        startValue = startValue,
        outTime = outgoing.time,
        outValue = outgoing.value,
        endTime = endTime,
        endValue = endValue,
        inTime = incoming.time,
        inValue = incoming.value,
        time = time,
    )

    fun autoTangents(
        previousTime: Float?,
        previousValue: Float?,
        time: Float,
        value: Float,
        nextTime: Float?,
        nextValue: Float?,
    ): ChannelTangents {
        val handles = CurveTangents.automatic(previousTime, previousValue, time, value, nextTime, nextValue)
        return ChannelTangents(KeyTangent(handles.inTime, handles.inValue), KeyTangent(handles.outTime, handles.outValue))
    }

    fun mirror(
        dragged: KeyTangent,
        partner: KeyTangent,
        timeScale: Float,
        valueScale: Float,
        mirrorLength: Boolean,
    ): KeyTangent? {
        val dx = dragged.time * timeScale
        val dy = dragged.value * valueScale
        val draggedLength = sqrt(dx * dx + dy * dy)
        if (draggedLength <= SOLVE_EPSILON) return null
        if (mirrorLength) return KeyTangent(-dragged.time, -dragged.value)

        val px = partner.time * timeScale
        val py = partner.value * valueScale
        val partnerLength = sqrt(px * px + py * py)
        val factor = -partnerLength / draggedLength
        return KeyTangent(dragged.time * factor, dragged.value * factor)
    }
}

object CurvePresets {
    val all get() = CurvePreset.all

    val categories: List<String> = all.map { it.category }.distinct()

    fun byId(id: String): CurvePreset? = CurvePreset.byId(id)

    fun of(category: String): List<CurvePreset> = all.filter { it.category == category }

    fun apply(preset: CurvePreset, start: Keyframe, end: Keyframe?) {
        start.interpolation = preset.interpolation
        if (preset.interpolation != CurveInterpolation.BEZIER || end == null) return

        val span = end.time - start.time
        val delta = end.value - start.value
        start.handleMode = HandleMode.FREE
        end.handleMode = HandleMode.FREE
        start.outgoing = KeyTangent(span * preset.outX, delta * preset.outY)
        end.incoming = KeyTangent(-span * (1f - preset.inX), -delta * (1f - preset.inY))
    }

    fun match(start: Keyframe, end: Keyframe?): CurvePreset? {
        if (start.interpolation == CurveInterpolation.CONSTANT) return byId("hold")
        if (start.interpolation == CurveInterpolation.LINEAR) return byId("linear")
        if (end == null) return null
        val span = end.time - start.time
        val delta = end.value - start.value
        if (span <= 0f) return null
        return all.firstOrNull { preset ->
            preset.interpolation == CurveInterpolation.BEZIER && matches(
                start.outgoing.time, span * preset.outX
            ) && matches(start.outgoing.value, delta * preset.outY) && matches(
                end.incoming.time, -span * (1f - preset.inX)
            ) && matches(end.incoming.value, -delta * (1f - preset.inY))
        }
    }

    private fun matches(actual: Float, expected: Float): Boolean = abs(actual - expected) <= 0.001f
}
