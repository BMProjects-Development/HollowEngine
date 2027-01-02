package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.Serializable
import net.minecraft.server.level.ServerPlayer
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.MoverType
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.bridge.ScenePlayerPosition
import ru.hollowhorizon.hollowengine.client.models.internal.hostYawDegrees
import ru.hollowhorizon.hollowengine.client.utils.math.rotateBy
import ru.hollowhorizon.hollowengine.common.animation.SceneMotion
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneOrNull
import ru.hollowhorizon.hollowengine.common.attachments.components.BodyRotation
import ru.hollowhorizon.hollowengine.common.colliders.hostRotation
import ru.hollowhorizon.hollowengine.common.attachments.components.bodyComponent
import ru.hollowhorizon.hollowengine.common.entities.NpcEntity
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.entities.objects.registry.worldObjectsOrNull
import ru.hollowhorizon.hollowengine.common.utils.math.*
import java.util.UUID
import kotlin.math.atan2
import ru.hollowhorizon.hollowengine.generated.Lang

@Serializable
enum class SceneCollision {
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Constraint.ChildOf.Collision.RESPECT)
    RESPECT,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Constraint.ChildOf.Collision.IGNORE)
    IGNORE,
}

/** Returns the actual world placement after collision resolution and axis constraints. */
fun interface SceneMovement {
    fun move(desired: SceneWorldSpace, collision: SceneCollision): SceneWorldSpace
    fun placementChanged() = Unit
}

/** Hosts with their own tick combine bound playback and Animator layers before moving. */
internal abstract class TickSceneMovement : SceneMovement {
    var staged = false
        private set

    fun claimStage(): AutoCloseable {
        check(!staged) { "Scene motion already belongs to a stage" }
        staged = true
        pending = null
        return AutoCloseable {
            staged = false
            placementChanged()
        }
    }

    var pending: SceneMove? = null
    open fun apply(request: SceneMove) = move(request.pose, request.collision)
}

internal val Entity.hasStagedMotion: Boolean
    get() = !level().isClientSide && (sceneOrNull?.context?.movement as? TickSceneMovement)?.staged == true

internal data class SceneMove(
    val pose: SceneWorldSpace,
    val collision: SceneCollision,
    val rotates: Boolean,
    val rigidLink: UUID? = null,
    val continuous: Boolean = false,
)

internal fun SceneContext.advance(motion: SceneMotion, collision: SceneCollision = SceneCollision.RESPECT): SceneWorldSpace? {
    if (motion.empty) return null
    val mover = movement ?: return null
    return mover.move(motion.from(worldSpace()), collision)
}

internal fun bodyYaw(rotation: QuatF, previous: Float): Float {
    val forward = Vec3f.Z_AXIS.rotateBy(rotation)
    if (forward.x * forward.x + forward.z * forward.z < 1e-10f) return previous
    val target = hostYawDegrees(Math.toDegrees(atan2(forward.x, forward.z).toDouble()).toFloat())
    return previous + Mth.wrapDegrees(target - previous)
}

internal class EntitySceneMovement(private val entity: Entity) : TickSceneMovement() {
    override fun placementChanged() {
        if (entity is WorldObjectEntity) entity.placementChanged()
    }

    override fun move(desired: SceneWorldSpace, collision: SceneCollision) =
        apply(SceneMove(desired, collision, desired.rotation != hostRotation(entity, 1f)))

    override fun apply(request: SceneMove): SceneWorldSpace {
        val (desired, collision, rotates) = request
        val level = entity.level()
        check(!level.isClientSide && level.server?.isSameThread == true) { "Scene motion requires the server thread" }
        val point = desired.position
        require(point.isFinite && desired.rotation.sqrLength().isFinite() && desired.rotation.sqrLength() > 0f)
        if (staged && entity.isAlive) {
            if (entity.isPassenger) entity.stopRiding()
            if (entity is NpcEntity) entity.savedVehicle = null
        }
        if (!entity.isAlive || entity.isPassenger) {
            if (entity is WorldObjectEntity) entity.updateFollowLink(null)
            return SceneWorldSpace.ofEntity(entity)
        }
        val delta = Vec3(point.x - entity.x, point.y - entity.y, point.z - entity.z)
        if (staged) entity.deltaMovement = Vec3.ZERO
        if (delta.lengthSqr() > 0.0) {
            val previous = entity.noPhysics
            try {
                entity.noPhysics = collision == SceneCollision.IGNORE
                entity.move(MoverType.SELF, delta)
            } finally {
                entity.noPhysics = previous
            }
            when (entity) {
                is ServerPlayer -> if (request.continuous) {
                    (entity.connection as ScenePlayerPosition.Sender).`hollowengine$syncScenePosition`()
                } else {
                    entity.connection.teleport(entity.x, entity.y, entity.z, entity.yRot, entity.xRot)
                }
                is WorldObjectEntity -> if (!staged) entity.server?.worldObjectsOrNull?.onUpdated(entity)
            }
        }
        val mode = entity.bodyComponent?.rotation ?: BodyRotation.DEFAULT
        if (mode != BodyRotation.LOCKED && rotates) {
            val rotation = desired.rotation.normed()
            when (entity) {
                is WorldObjectEntity -> entity.placementRotation = if (mode == BodyRotation.YAW)
                    QuatF(rotation.toEulers(order = EulerOrder.YXZ).y.deg, Vec3f.Y_AXIS) else rotation
                is NpcEntity -> entity.applySceneTurn(bodyYaw(rotation, entity.yBodyRot))
                is LivingEntity -> {
                    val yaw = bodyYaw(rotation, entity.yBodyRot)
                    entity.yBodyRot = yaw
                    if (entity !is ServerPlayer) entity.yRot = yaw
                }
                else -> entity.yRot = bodyYaw(rotation, entity.yRot)
            }
        }
        val actual = SceneWorldSpace.ofEntity(entity)
        if (entity is WorldObjectEntity) {
            val link = request.rigidLink?.takeIf {
                mode == BodyRotation.DEFAULT && actual.position.distanceSquared(point) < 1e-12
            }
            entity.updateFollowLink(link)
        }
        return actual
    }
}
