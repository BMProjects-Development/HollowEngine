package ru.hollowhorizon.hollowengine.client.camera

import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionPoints
import ru.hollowhorizon.hollowengine.common.scene.SceneCamera
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.UUID

/** Block coordinates stay in double precision. Rotation is pitch, yaw, roll in degrees. */
data class CameraTransform(val eye: Vec3, val rotation: Vec3f, val fov: Float) {
    internal fun orientation() = CameraPose(rotation = rotation).orientation()

    internal fun localView(): Matrix4f = Matrix4f().rotation(orientation().conjugate())
        .translate(-eye.x.toFloat(), -eye.y.toFloat(), -eye.z.toFloat())

    internal fun valid() = eye.x.isFinite() && eye.y.isFinite() && eye.z.isFinite() &&
        rotation.sqrLength().isFinite() && fov.isFinite() && fov > 0f && fov < 180f

    companion object {
        internal fun local(view: Matrix4f, fov: Float): CameraTransform {
            val eye = view.originAffine(Vector3f())
            val angles = view.getNormalizedRotation(Quaternionf()).conjugate().getEulerAnglesYXZ(Vector3f())
            val degrees = 180f / Math.PI.toFloat()
            return CameraTransform(Vec3(eye.x.toDouble(), eye.y.toDouble(), eye.z.toDouble()),
                Vec3f(-angles.x * degrees, 180f - angles.y * degrees, angles.z * degrees), fov)
        }
    }
}

/** The original lens and eye stay fixed for distance and visibility tests throughout evaluation. */
data class CameraContext(
    val viewId: UUID,
    val original: CameraTransform,
    val level: ClientLevel?,
    val viewer: Entity?,
    val seconds: Float,
    val partialTick: Float,
    val aspect: Float,
    val camera: SceneCamera? = null,
    val current: CameraTransform = original,
)

/** Implement on a scene camera component or register a shared implementation through [global]. */
fun interface CameraModifier {
    fun modify(context: CameraContext): CameraTransform

    companion object {
        val global = ExtensionPoints.create("hollowengine:camera/modifiers".rl, CameraModifier::class)
    }
}

internal fun CameraContext.resolveModifiers(
    shared: Iterable<CameraModifier> = CameraModifier.global.extensions,
): CameraTransform {
    var context = this
    fun apply(modifier: CameraModifier) {
        val next = modifier.modify(context)
        if (next.valid()) context = context.copy(current = next)
    }
    val node = camera?.sceneObject
    if (node != null && !node.isRemoved) {
        for ((id, component) in node.components) {
            if (component is CameraModifier && node.componentEnabled(id)) apply(component)
        }
    }
    for (modifier in shared) apply(modifier)
    return context.current
}
