package ru.hollowhorizon.hollowengine.client.ui.widgets

import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.ui.SpringFloat
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow

/** Screen-plane offset per unit of forward depth, and the depth of the subject under the pointer. */
internal class OrbitPointer(val offset: Vector3f, val depth: Float?) {
    // When looking into the sky, keep navigation on a local scale (one block to one chunk).
    fun navigationDepth(radius: Float) = depth ?: orbitRadius(radius)

    fun orbitRadius(radius: Float) = if (depth == null) radius.coerceIn(1f, 16f) else radius
}

/** Model zoom changes the orbit radius. World zoom can keep moving past either radius limit. */
internal class SceneOrbitZoom(initial: Float, private val far: Float) {
    private val radius = SpringFloat(initial, rest = 0.0005f)
    private var pointer: OrbitPointer? = null
    private var remaining = 0f
    private var lastFrame = 0L
    val distance get() = radius.value.coerceIn(MIN_RADIUS, far)

    fun snapTo(value: Float) {
        pointer = null
        remaining = 0f
        radius.snapTo(value.coerceIn(MIN_RADIUS, far))
    }

    fun scroll(delta: Float) {
        if (delta == 0f || !delta.isFinite()) return
        val factor = if (delta > 0) STEP else 1f / STEP
        radius.target = (radius.target * factor).coerceIn(MIN_RADIUS, MODEL_LIMIT)
    }

    fun scrollWorld(delta: Float, cursor: OrbitPointer) {
        val depth = cursor.navigationDepth(distance).coerceIn(MIN_RADIUS, far)
        remaining = if (remaining * delta < 0f) 0f else remaining * (depth / distance).coerceAtMost(1f)
        radius.snapTo(depth)
        pointer = cursor
        val scale = cursor.orbitRadius(depth + remaining)
        remaining += scale.coerceIn(MIN_STEP_DEPTH, far) * (STEP.pow(delta.coerceIn(-1f, 1f)) - 1f)
    }

    fun advance(frameNanos: Long, viewport: SceneViewportState) {
        val previous = lastFrame
        lastFrame = frameNanos
        val cursor = pointer
        if (cursor == null) {
            radius.advance(frameNanos)
            return
        }
        if (previous == 0L || frameNanos <= previous) return
        val seconds = (frameNanos - previous) * 1e-9f
        val next = remaining * exp(-seconds / ZOOM_TIME)
        val step = if (abs(next) < REST) remaining else remaining - next
        remaining -= step
        val before = distance
        radius.snapTo(cursor.orbitRadius(before + step).coerceIn(MIN_RADIUS, far))
        val excess = step - (distance - before)
        val shift = Vector3f(cursor.offset).mul(-step)
        if (excess != 0f) shift.fma(-excess, viewport.cameraBasis().forward)
        viewport.targetX += shift.x
        viewport.targetY += shift.y
        viewport.targetZ += shift.z
        if (remaining == 0f) pointer = null
    }

    companion object {
        private const val ZOOM_TIME = 0.075f
        private const val REST = 0.0005f
        const val MODEL_LIMIT = 60f
        private const val MIN_RADIUS = 0.3f
        private const val MIN_STEP_DEPTH = 1f
        private const val STEP = 1.1f
    }
}
