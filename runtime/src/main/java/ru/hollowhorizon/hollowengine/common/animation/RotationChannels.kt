package ru.hollowhorizon.hollowengine.common.animation

import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.common.utils.math.*

/** Graph visibility is independent of the per-channel playback switches. */
@Serializable
data class TrackEditing(val visible: Boolean = true, val locked: Boolean = false)

/** View angles are offsets from the forward direction of the mount. Interpolate before changing axes. */
@Serializable
enum class RotationChannels {
    XYZ, VIEW_EULER, VIEW_QUATERNION;

    fun orientation(values: Vec3f, w: Float = 1f): QuatF {
        if (this == XYZ) return eulerRotationXyz(values)
        val angles = if (this == VIEW_EULER) values else {
            val q = QuatF(values.x, values.y, values.z, w)
            if (q.sqrLength() <= 1e-12f) return QuatF.IDENTITY
            q.normed().toEulers()
        }
        return MutableQuatF().rotate((-angles.y).deg, Vec3f.Y_AXIS)
            .rotate((-angles.x).deg, Vec3f.X_AXIS).rotate(angles.z.deg, Vec3f.Z_AXIS)
    }

    fun toXyz(values: Vec3f, w: Float) = orientation(values, w).eulerDegreesXyz()

    fun fromXyz(xyz: Vec3f): Vec3f {
        if (this == XYZ) return xyz
        val angles = eulerRotationXyz(xyz).toEulers(order = EulerOrder.YXZ)
        return Vec3f(-angles.x, -angles.y, angles.z)
    }
}
