package ru.hollowhorizon.hollowengine.common.utils.math

import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.round

/** Euler degrees as a rotation turned about X, then Y, then Z. */
fun eulerRotationXyz(degrees: Vec3f): QuatF = MutableQuatF()
    .setIdentity()
    .rotate(degrees.x.deg, Vec3f.X_AXIS)
    .rotate(degrees.y.deg, Vec3f.Y_AXIS)
    .rotate(degrees.z.deg, Vec3f.Z_AXIS)

/** Choose the equivalent XYZ angles closest to the last displayed or sampled rotation. */
fun QuatF.eulerDegreesXyz(reference: Vec3f = Vec3f.ZERO): Vec3f {
    val x = x.toDouble()
    val y = y.toDouble()
    val z = z.toDouble()
    val w = w.toDouble()
    val cosZ = w * w + x * x - y * y - z * z
    val sinZ = 2.0 * (z * w - x * y)
    val cosY = hypot(cosZ, sinZ)
    val sinY = 2.0 * (x * z + w * y)
    if (cosY <= 1e-6 * (x * x + y * y + z * z + w * w)) {
        val sign = if (sinY < 0.0) -1f else 1f
        val combined = Math.toDegrees(2.0 * atan2(x, w)).toFloat()
        return Vec3f(
            nearestAngle(combined - sign * reference.z, reference.x),
            nearestAngle(sign * 90f, reference.y),
            reference.z,
        )
    }

    val pitch = Math.toDegrees(atan2(2.0 * (x * w - y * z), w * w + z * z - x * x - y * y)).toFloat()
    val yaw = Math.toDegrees(atan2(sinY, cosY)).toFloat()
    val roll = Math.toDegrees(atan2(sinZ, cosZ)).toFloat()
    fun near(x: Float, y: Float, z: Float) = Vec3f(
        nearestAngle(x, reference.x), nearestAngle(y, reference.y), nearestAngle(z, reference.z),
    )
    val primary = near(pitch, yaw, roll)
    val alternate = near(pitch + 180f, 180f - yaw, roll + 180f)
    val a = primary - reference
    val b = alternate - reference
    return if ((b dot b) < (a dot a)) alternate else primary
}

private fun nearestAngle(angle: Float, reference: Float): Float =
    angle + 360f * round((reference - angle) / 360f)
