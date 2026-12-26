package ru.hollowhorizon.hollowengine.client.render.lighting

import org.joml.Vector3fc

/**
 * Camera-relative world position in blocks and linear RGB. A spotlight points away from the source.
 * The cosines delimit the fully lit and unlit regions. A point light uses −1 for both.
 */
class SceneLight internal constructor(
    val position: Vector3fc,
    val direction: Vector3fc,
    val color: Vector3fc,
    val intensity: Float,
    val range: Float,
    val innerCos: Float,
    val outerCos: Float,
) {
    val isSpot: Boolean get() = outerCos >= 0f

    internal val importance: Double = run {
        val radiusSquared = range.toDouble() * range
        val coverage = radiusSquared / (radiusSquared + position.lengthSquared())
        coverage * intensity * maxOf(color.x(), color.y(), color.z())
    }
}
