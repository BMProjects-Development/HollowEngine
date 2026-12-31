package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.world.entity.Entity
import org.joml.Quaterniond
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.client.utils.math.conjugate
import ru.hollowhorizon.hollowengine.client.utils.math.rotateBy
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.colliders.hostPosition
import ru.hollowhorizon.hollowengine.common.colliders.hostRotation
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import kotlin.math.abs

/**
 * Double-precision world placement of a [Scene] root.
 * Subtracting origins in `Double` before building relative `Float` matrices prevents float32 jitter at large coordinates.
 */
data class SceneWorldSpace(
    val position: Vector3d = Vector3d(),
    val rotation: QuatF = QuatF.IDENTITY,
    val scale: Vec3f = Vec3f.ONES,
) {
    fun toWorld(local: Vec3f, out: Vector3d = Vector3d()): Vector3d {
        out.set(local.x.toDouble(), local.y.toDouble(), local.z.toDouble())
        out.mul(scale.x.toDouble(), scale.y.toDouble(), scale.z.toDouble())
        Quaterniond(rotation.x.toDouble(), rotation.y.toDouble(), rotation.z.toDouble(), rotation.w.toDouble())
            .normalize().transform(out)
        return out.add(position)
    }

    /**
     * Builds the transform matrix mapping points/frames from [other]'s scene space into `this` scene's space:
     * `S_this^-1 * R_this^-1 * T(other.position - this.position) * R_other * S_other`.
     */
    fun matrixFrom(other: SceneWorldSpace, out: MutableMat4f = MutableMat4f()): MutableMat4f {
        val dx = (other.position.x - position.x).toFloat()
        val dy = (other.position.y - position.y).toFloat()
        val dz = (other.position.z - position.z).toFloat()
        val invScale = Vec3f(safeInverseScale(scale.x), safeInverseScale(scale.y), safeInverseScale(scale.z))
        return out
            .setIdentity()
            .scale(invScale)
            .rotate(rotation.conjugate())
            .translate(dx, dy, dz)
            .rotate(other.rotation)
            .scale(other.scale)
    }

    companion object {
        val IDENTITY = SceneWorldSpace()
        private const val MIN_SCALE = 1e-6f

        private fun safeInverseScale(value: Float): Float =
            if (!value.isFinite() || abs(value) < MIN_SCALE) 1f else 1f / value

        fun ofEntity(entity: Entity, partialTick: Float = 1f): SceneWorldSpace {
            val pos = hostPosition(entity, partialTick)
            return SceneWorldSpace(
                position = Vector3d(pos.x, pos.y, pos.z),
                rotation = hostRotation(entity, partialTick),
            )
        }
    }
}

/** Absolute coordinates of this node's origin, including the scene's placement. */
fun SceneObject.worldPosition(out: Vector3d = Vector3d()): Vector3d =
    scene.context.worldSpace().toWorld(worldTransform.getTranslation(), out)

/** Factor an explicitly placed root into its host turn and the original model transform. */
internal fun SceneObject.extractPlacementRotation(): QuatF? {
    val placed = poseOverride() ?: return null
    val base = baseTransform().rotation
    val turn = (placed.rotation * base.conjugate()).normed()
    if (abs(turn.w) >= 1f) return null
    val offset = placed.translation.rotateBy(turn.conjugate())
    applyAuthoredPose(TrsTransformF().setCompositionOf(offset, base, placed.scale), replicate = false)
    return turn
}
