package ru.hollowhorizon.hollowengine.common.entities.objects

import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.client.utils.math.conjugate
import ru.hollowhorizon.hollowengine.client.utils.math.rotateBy
import ru.hollowhorizon.hollowengine.common.attachments.sync.EntityStateSync
import ru.hollowhorizon.hollowengine.common.scene.applyAuthoredPose
import ru.hollowhorizon.hollowengine.common.scene.copyValidatedPoseTo
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import kotlin.math.abs

/** The entity carries the world placement. The scene root keeps its authored pivot and local turn. */
internal class WorldObjectTransform(
    val position: Vector3d,
    val localTransform: TrsTransformF,
    val orientation: QuatF = QuatF.IDENTITY,
) {
    val worldPosition: Vector3d
        get() {
            val offset = localTransform.translation.rotateBy(orientation)
            return Vector3d(position).add(offset.x.toDouble(), offset.y.toDouble(), offset.z.toDouble())
        }

    val worldRotation: QuatF get() = (orientation * localTransform.rotation).normed()

    fun withWorldPose(origin: Vector3d, rotation: QuatF = worldRotation, scale: Vec3f = localTransform.scale): WorldObjectTransform {
        val turn = if (rotation == worldRotation) orientation else (rotation * localTransform.rotation.conjugate()).normed()
        val offset = localTransform.translation.rotateBy(turn)
        val anchor = Vector3d(origin).sub(offset.x.toDouble(), offset.y.toDouble(), offset.z.toDouble())
        val local = TrsTransformF().setCompositionOf(localTransform.translation, localTransform.rotation, scale)
        return WorldObjectTransform(anchor, local, turn)
    }

    fun applyTo(target: WorldObjectEntity): Boolean {
        if (target.constrainedPlacement || !position.isFinite) return false
        val length = orientation.sqrLength()
        if (!length.isFinite() || length <= 1e-12f) return false
        val pose = localTransform.copyValidatedPoseTo(TrsTransformF()) ?: return false
        target.placementRotation = if (abs(length - 1f) <= 1e-6f) orientation else orientation.normed()
        target.snapPosition(position.x, position.y, position.z)
        target.sceneObjectOrNull?.applyAuthoredPose(pose, replicate = !target.level().isClientSide)
        if (!target.level().isClientSide) EntityStateSync.markDirty(target)
        target.onComponentsChanged()
        return true
    }

    companion object {
        fun capture(target: WorldObjectEntity) = WorldObjectTransform(
            Vector3d(target.x, target.y, target.z),
            TrsTransformF().also { pose -> target.sceneObjectOrNull?.localTransform?.let(pose::set) },
            target.placementRotation,
        )
    }
}
