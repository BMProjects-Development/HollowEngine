package ru.hollowhorizon.hollowengine.common.utils.math

import kotlin.math.abs
import kotlin.math.sqrt

private const val MIN_ORTHO_LENGTH = 1.0e-6f
private const val MIN_QUAT_LENGTH_SQ = 1.0e-12f

/** True when every element of this matrix is finite. */
fun Mat4f.isFinite(): Boolean =
    m00.isFinite() && m01.isFinite() && m02.isFinite() && m03.isFinite() &&
        m10.isFinite() && m11.isFinite() && m12.isFinite() && m13.isFinite() &&
        m20.isFinite() && m21.isFinite() && m22.isFinite() && m23.isFinite() &&
        m30.isFinite() && m31.isFinite() && m32.isFinite() && m33.isFinite()

/** Normalizes this quaternion into a deterministic unit hemisphere, or returns `null` if it is non-finite or near zero length. */
fun QuatF.canonicalUnitOrNull(): QuatF? {
    if (!x.isFinite() || !y.isFinite() || !z.isFinite() || !w.isFinite()) return null
    val lenSq = sqrLength()
    if (!lenSq.isFinite() || lenSq <= MIN_QUAT_LENGTH_SQ) return null
    val invLen = 1f / sqrt(lenSq)
    var nx = x * invLen
    var ny = y * invLen
    var nz = z * invLen
    var nw = w * invLen
    val flip = nw < -1.0e-7f || (abs(nw) <= 1.0e-7f && (
        nx < -1.0e-7f || (abs(nx) <= 1.0e-7f && (
            ny < -1.0e-7f || (abs(ny) <= 1.0e-7f && nz < 0f)
        ))
    ))
    if (flip) {
        nx = -nx; ny = -ny; nz = -nz; nw = -nw
    }
    return QuatF(nx, ny, nz, nw)
}

/** Normalizes this quaternion into a deterministic unit hemisphere, falling back to [QuatF.IDENTITY]. */
fun QuatF.canonicalUnit(): QuatF = canonicalUnitOrNull() ?: QuatF.IDENTITY

/**
 * Decomposes this affine matrix into finite, deterministic TRS components using Gram-Schmidt orthonormalization and
 * [Mat3f.getRotation], guarding against shear, negative scale, and zero/degenerate axes.
 */
fun Mat4f.decomposeSafely(fallbackRotation: QuatF = QuatF.IDENTITY): TrsTransformF? {
    if (!isFinite()) return null
    val translation = Vec3f(m03, m13, m23)
    val c0 = Vec3f(m00, m10, m20)
    val c1 = Vec3f(m01, m11, m21)
    val c2 = Vec3f(m02, m12, m22)
    val rawSx = c0.length()
    val rawSy = c1.length()
    val rawSz = c2.length()
    if (!rawSx.isFinite() || !rawSy.isFinite() || !rawSz.isFinite()) return null

    val basis = Mat3f(c0, c1, c2)
    val signX = if (basis.determinant() < 0f) -1f else 1f
    val fallback = fallbackRotation.canonicalUnit()

    if (rawSx < MIN_ORTHO_LENGTH || rawSy < MIN_ORTHO_LENGTH || rawSz < MIN_ORTHO_LENGTH) {
        return TrsTransformF().setCompositionOf(translation, fallback, Vec3f(rawSx * signX, rawSy, rawSz))
    }

    val u0 = c0 * (signX / rawSx)
    val o1 = c1 - u0 * c1.dot(u0)
    val o1Len = o1.length()
    if (!o1Len.isFinite() || o1Len < MIN_ORTHO_LENGTH) {
        return TrsTransformF().setCompositionOf(translation, fallback, Vec3f(rawSx * signX, rawSy, rawSz))
    }
    val u1 = o1 * (1f / o1Len)
    val o2 = u0.cross(u1, MutableVec3f())
    val o2Len = o2.length()
    if (!o2Len.isFinite() || o2Len < MIN_ORTHO_LENGTH) {
        return TrsTransformF().setCompositionOf(translation, fallback, Vec3f(rawSx * signX, rawSy, rawSz))
    }
    val u2 = Vec3f(o2.x / o2Len, o2.y / o2Len, o2.z / o2Len)

    val sx = c0.dot(u0)
    val sy = c1.dot(u1)
    val sz = c2.dot(u2)
    if (!sx.isFinite() || !sy.isFinite() || !sz.isFinite()) return null

    val rotation = Mat3f(u0, u1, u2).getRotation().canonicalUnitOrNull() ?: fallback
    return TrsTransformF().setCompositionOf(translation, rotation, Vec3f(sx, sy, sz))
}

/** Blends this TRS transform in-place towards [target] by [weight] in `[0, 1]`. */
fun TrsTransformF.blendTowards(target: TrsTransformF, weight: Float) {
    val w = weight.coerceIn(0f, 1f)
    if (w <= 0f) return
    if (w >= 1f) {
        setCompositionOf(Vec3f(target.translation), target.rotation.canonicalUnit(), Vec3f(target.scale))
        return
    }
    val t = MutableVec3f(translation).mix(target.translation, w)
    val q = rotation.canonicalUnit().mix(target.rotation.canonicalUnit(), w, MutableQuatF()).canonicalUnit()
    val s = MutableVec3f(scale).mix(target.scale, w)
    setCompositionOf(t, q, s)
}
