package ru.hollowhorizon.hollowengine.client.vfx

import ru.hollowhorizon.hollowengine.client.utils.math.rotateBy
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.*

/**
 * Where a node sits, kept as position, rotation and scale rather than a matrix.
 */
class VfxFrame {
    val position = MutableVec3f()
    val rotation = MutableQuatF()
    val scale = MutableVec3f(Vec3f.ONES)
    private var placement: Mat4f? = null

    fun set(other: VfxFrame): VfxFrame {
        placement = null
        position.set(other.position)
        rotation.set(other.rotation)
        scale.set(other.scale)
        return this
    }

    /** The scene owns placement. Particle following can also use rotation and scale independently. */
    internal fun read(node: SceneObject, parent: VfxFrame?) {
        val matrix = node.worldTransform
        placement = matrix
        position.set(matrix.m03, matrix.m13, matrix.m23)
        val local = node.localTransform
        if (parent == null) {
            rotation.set(local.rotation)
            scale.set(local.scale)
        } else {
            parent.rotation.mul(local.rotation, rotation)
            scale.set(parent.scale.x * local.scale.x, parent.scale.y * local.scale.y, parent.scale.z * local.scale.z)
        }
    }

    /** A point of this frame, in whatever space the frame itself is expressed in. */
    fun transformPoint(point: Vec3f, into: MutableVec3f): MutableVec3f {
        placement?.let { return it.transform(point, 1f, into) }
        val scaled = MutableVec3f(point.x * scale.x, point.y * scale.y, point.z * scale.z)
            .rotateInPlace(rotation)
        return into.set(position).add(scaled)
    }

    /** A direction of this frame: rotated and scaled, but not moved. */
    fun transformDirection(direction: Vec3f, into: MutableVec3f): MutableVec3f {
        placement?.let { return it.transform(direction, 0f, into) }
        val scaled = MutableVec3f(
            direction.x * scale.x,
            direction.y * scale.y,
            direction.z * scale.z,
        ).rotateInPlace(rotation)
        return into.set(scaled)
    }

    /** The part of this frame particles follow, once the author has said what they follow. */
    fun toFollowedMatrix(into: MutableMat4f, rotation: Boolean, scale: Boolean): MutableMat4f {
        if (rotation && scale) placement?.let { return into.set(it) }
        into.setIdentity().translate(position)
        if (rotation) into.rotate(this.rotation)
        if (scale) into.scale(this.scale)
        return into
    }

    private fun MutableVec3f.rotateInPlace(quaternion: QuatF): MutableVec3f {
        val rotated = (this as Vec3f).rotateBy(quaternion)
        return set(rotated.x, rotated.y, rotated.z)
    }

    companion object {
        /** Euler degrees as a quaternion, applied X then Y then Z. */
        fun eulerOf(euler: Vec3f): QuatF = eulerRotationXyz(euler)
    }
}
