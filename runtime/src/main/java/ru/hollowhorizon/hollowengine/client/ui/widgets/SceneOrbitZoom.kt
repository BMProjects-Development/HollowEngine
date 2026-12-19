package ru.hollowhorizon.hollowengine.client.ui.widgets

import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.ui.SpringFloat
import kotlin.math.pow

/** Screen-plane offset per unit of forward depth, and the depth of the subject under the pointer. */
internal class OrbitPointer(val offset: Vector3f, val depth: Float?)

/** The spring tracks travel along the pointer ray. Only the orbit radius has limits in a world view. */
internal class SceneOrbitZoom(initial: Float, private val far: Float) {
    private val travel = SpringFloat(initial, rest = 0.0005f)
    private var pointer: OrbitPointer? = null
    val moving get() = pointer != null
    val distance get() = travel.value.coerceIn(MIN_RADIUS, far)

    fun snapTo(radius: Float) {
        pointer = null
        travel.snapTo(radius.coerceIn(MIN_RADIUS, far))
    }

    fun scroll(delta: Float, cursor: OrbitPointer? = null) {
        if (delta == 0f || !delta.isFinite()) return
        if (cursor == null) {
            val factor = if (delta > 0) STEP else 1f / STEP
            travel.target = (travel.target * factor).coerceIn(MIN_RADIUS, MODEL_LIMIT)
            return
        }
        if ((travel.target - travel.value) * delta < 0f) snapTo(distance)
        pointer = cursor
        val radius = travel.target.coerceIn(MIN_STEP_DEPTH, far)
        travel.target += radius * (STEP.pow(delta.coerceIn(-1f, 1f)) - 1f)
    }

    fun advance(frameNanos: Long, viewport: SceneViewportState) {
        val before = travel.value
        val radius = distance
        travel.advance(frameNanos)
        val cursor = pointer ?: return
        val step = travel.value - before
        if (step != 0f) {
            val excess = step - (distance - radius)
            val shift = Vector3f(cursor.offset).mul(-step)
            if (excess != 0f) shift.fma(-excess, viewport.cameraBasis().forward)
            viewport.targetX += shift.x
            viewport.targetY += shift.y
            viewport.targetZ += shift.z
        }
        if (travel.value == travel.target) snapTo(distance)
    }

    companion object {
        const val MODEL_LIMIT = 60f
        private const val MIN_RADIUS = 0.3f
        private const val MIN_STEP_DEPTH = 1f
        private const val STEP = 1.1f
    }
}
