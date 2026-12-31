package ru.hollowhorizon.hollowengine.common.ui.panels

import org.joml.Matrix4f
import org.joml.Vector3f

internal object UiPanelPicking {
    /** The back face reverses U so the image reads left to right on either side. */
    fun hitOf(
        placement: Matrix4f, x: Double, y: Double, z: Double, look: Vector3f,
        doubleSided: Boolean = false, captured: Boolean = false,
    ): Pair<Double, Pair<Float, Float>>? {
        if (!placement.isFinite || placement.determinant() == 0f) return null
        val inverse = Matrix4f(placement).invert()
        if (!inverse.isFinite) return null
        val origin = inverse.transformDirection(Vector3f(
            (x - placement.m30()).toFloat(), (y - placement.m31()).toFloat(), (z - placement.m32()).toFloat(),
        ))
        val direction = inverse.transformDirection(Vector3f(look))
        if (!doubleSided && origin.z <= 0f) return null
        val t = -origin.z / direction.z
        if (!t.isFinite() || t <= 0f) return null
        val u = origin.x + direction.x * t
        val v = origin.y + direction.y * t
        if (!u.isFinite() || !v.isFinite() || !captured && (u !in -0.5f..0.5f || v !in -0.5f..0.5f)) return null
        val distance = t.toDouble() * look.length()
        return distance to ((if (origin.z < 0f) 0.5f - u else 0.5f + u) to (0.5f - v))
    }

    fun isOccluded(distance: Double, blockDistance: Double?, entityDistance: Double?): Boolean =
        (blockDistance != null && blockDistance < distance - BLOCK_MARGIN) ||
            (entityDistance != null && entityDistance < distance)

    /** Panels may lie on a block face; entities get no such tolerance. */
    private const val BLOCK_MARGIN = 0.05
}
