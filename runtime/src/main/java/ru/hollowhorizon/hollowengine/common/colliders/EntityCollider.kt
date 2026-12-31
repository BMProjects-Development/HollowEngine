package ru.hollowhorizon.hollowengine.common.colliders

import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.client.models.internal.hostYawDegrees
import ru.hollowhorizon.hollowengine.client.utils.math.rotateBy
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.models.acceptsPose
import ru.hollowhorizon.hollowengine.common.models.hasModelArmature
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.hasMountedModel
import ru.hollowhorizon.hollowengine.common.scene.sharesSpaceWith
import ru.hollowhorizon.hollowengine.common.utils.math.*
import kotlin.math.sqrt

/** One collider of an entity, where it is in the world for one tick or one frame. */
class EntityCollider(
    val name: String,
    val bone: String?,
    val spec: Collider,
    val volume: ColliderVolume,
)

/**
 * Places every enabled [Collider] in this active [SceneObject] branch onto the world
 * around [origin]. [toEntity] transforms scene space to linear world space around [origin].
 */
internal fun SceneObject.placeSceneColliders(
    toEntity: Mat4f,
    origin: Vec3,
    alignedScaleMatrix: Mat4f = toEntity,
): List<EntityCollider> {
    if (isRemoved || !isActive) return emptyList()
    val placed = ArrayList<EntityCollider>()
    fun visit(node: SceneObject, modelScale: Mat4f) {
        if (node.isRemoved || !node.isActive || !sharesSpaceWith(node)) return
        val nextModelScale = if ((node.hasMountedModel || node.hasModelArmature()) && modelScale === toEntity) {
            toEntity.mul(node.worldTransform, MutableMat4f())
        } else {
            modelScale
        }
        val canHoldColliders = node.modelSource == null || node.acceptsPose
        if (canHoldColliders) {
            var holder: Mat4f? = null
            val boneName = if (node.modelSource != null) node.poseName else null
            for ((id, component) in node.components) {
                if (component !is Collider || !node.componentEnabled(id)) continue
                val transform = holder ?: toEntity.mul(node.worldTransform, MutableMat4f()).also { holder = it }
                val alignedScale = if (node.modelSource == null) transform else nextModelScale
                placed += EntityCollider(component.id, boneName, component, component.place(transform, alignedScale, origin))
            }
        }
        for (child in node.physicalChildren) visit(child, nextModelScale)
    }
    visit(this, alignedScaleMatrix)
    return placed
}

/** Whether any active node in this [SceneObject] subtree holds an enabled [Collider] component. */
internal fun SceneObject.hasActiveColliders(): Boolean {
    if (isRemoved || !isActive) return false
    for (ref in scene.activeBindings(Collider::class)) {
        val node = ref.owner as? SceneObject ?: continue
        if (!node.isRemoved && sharesSpaceWith(node) && (node.modelSource == null || node.acceptsPose) && node.isInBranch(this)) return true
    }
    return false
}

/**
 * Collects every enabled [Collider] in this active [SceneObject] branch.
 */
internal fun SceneObject.collectSceneColliderSpecs(): List<Pair<String?, Collider>> {
    if (isRemoved || !isActive) return emptyList()
    val specs = ArrayList<Pair<String?, Collider>>()
    fun visit(node: SceneObject) {
        if (node.isRemoved || !node.isActive || !sharesSpaceWith(node)) return
        if (node.modelSource == null || node.acceptsPose) {
            val boneName = if (node.modelSource != null) node.poseName else null
            for ((id, component) in node.components) {
                if (component is Collider && node.componentEnabled(id)) {
                    specs += boneName to component
                }
            }
        }
        for (child in node.physicalChildren) visit(child)
    }
    visit(this)
    return specs
}

/** Where [holder] carries this collider to: its shape inside its box, which keeps only where its center goes when world-aligned. */
internal fun Collider.place(holder: Mat4f, toEntity: Mat4f, origin: Vec3): ColliderVolume =
    ColliderShapeFactories.place(shape, frame(holder, toEntity, origin))

private fun Collider.frame(holder: Mat4f, toEntity: Mat4f, origin: Vec3): ColliderBox {
    if (alignment == ColliderAlignment.ORIENTED) return ColliderBox.of(
        holder.mul(localMatrix(), MutableMat4f()), origin
    )

    val center = holder.transform(offset, 1f, MutableVec3f())
    val scale = toEntity.uniformScale()
    return ColliderBox.aligned(
        origin.add(center.x.toDouble(), center.y.toDouble(), center.z.toDouble()),
        Vec3(size.x * scale / 2.0, size.y * scale / 2.0, size.z * scale / 2.0),
    )
}

/** [fitEntityBox] around the enabled `Collider` components under [root], placed by [toEntity]. */
internal fun fitEntityBox(root: SceneObject, toEntity: Mat4f = Mat4f.IDENTITY): Pair<Float, Float>? =
    fitEntityBox(root.placeSceneColliders(toEntity, Vec3.ZERO))

/**
 * A square entity box, width to height, around [colliders] placed relative to the entity's feet. The
 * width reaches the corner farthest from the vertical line through the feet, so the box holds whichever
 * way the entity turns; the height reaches the highest corner. Null when nothing is above the feet.
 */
fun fitEntityBox(colliders: List<EntityCollider>): Pair<Float, Float>? {
    var radius = 0.0
    var top = 0.0
    colliders.forEach { collider ->
        collider.volume.frame.corners().forEach { corner ->
            radius = maxOf(radius, sqrt(corner.x * corner.x + corner.z * corner.z))
            top = maxOf(top, corner.y)
        }
    }
    if (top <= 0.0 || radius <= 0.0) return null
    return (radius * 2.0).toFloat() to top.toFloat()
}

/**
 * Model space to the world around the entity: the node's own transform, turned with the entity's body.
 * The entity's position is left out; colliders add it in double precision.
 */
internal fun hostLinearMatrix(host: Entity, partialTick: Float): MutableMat4f =
    MutableMat4f().rotate(hostRotation(host, partialTick))

/** Where a model node carried by [host] stands in the world: its own transform, then the host's. */
fun resolveNodeWorldTransform(host: Entity, partialTick: Float, local: TrsTransformF? = null): TrsTransformF {
    val position = hostPosition(host, partialTick)
    val hostRotation = hostRotation(host, partialTick)
    val offset = local?.translation?.rotateBy(hostRotation) ?: Vec3f.ZERO
    val worldTranslation = Vec3f(
        (position.x + offset.x).toFloat(), (position.y + offset.y).toFloat(), (position.z + offset.z).toFloat(),
    )
    if (local == null) return TrsTransformF().setCompositionOf(worldTranslation, hostRotation, Vec3f.ONES)
    val worldRotation = MutableQuatF(hostRotation).mul(local.rotation).norm()
    return TrsTransformF().setCompositionOf(worldTranslation, worldRotation, local.scale)
}

/** How the host turns what it carries: world objects carry an orientation, other entities use body yaw. */
internal fun hostRotation(host: Entity, partialTick: Float): QuatF {
    if (host is WorldObjectEntity) return host.rotationAt(partialTick)
    val yaw = when (host) {
        is LivingEntity -> Mth.rotLerp(partialTick, host.yBodyRotO, host.yBodyRot)
        else -> Mth.rotLerp(partialTick, host.yRotO, host.yRot)
    }
    return QuatF(hostYawDegrees(yaw).deg, Vec3f.Y_AXIS)
}

/** Where the host carries things from. */
internal fun hostPosition(host: Entity, partialTick: Float): Vec3 = Vec3(
    Mth.lerp(partialTick.toDouble(), host.xOld, host.x),
    Mth.lerp(partialTick.toDouble(), host.yOld, host.y),
    Mth.lerp(partialTick.toDouble(), host.zOld, host.z),
)

private fun Mat4f.uniformScale(): Float {
    val x = transform(Vec3f.X_AXIS, 0f, MutableVec3f()).length()
    val y = transform(Vec3f.Y_AXIS, 0f, MutableVec3f()).length()
    val z = transform(Vec3f.Z_AXIS, 0f, MutableVec3f()).length()
    return (x + y + z) / 3f
}
