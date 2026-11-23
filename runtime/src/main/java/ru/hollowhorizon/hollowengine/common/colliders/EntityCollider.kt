package ru.hollowhorizon.hollowengine.common.colliders

import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.ModelSceneInstance
import ru.hollowhorizon.hollowengine.client.models.internal.hostYawDegrees
import ru.hollowhorizon.hollowengine.client.utils.math.rotateBy
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.models.ModelRig
import ru.hollowhorizon.hollowengine.common.models.hasModelArmature
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.utils.math.*
import kotlin.math.sqrt

/** One collider of an entity, where it is in the world for one tick or one frame. */
class EntityCollider(
    val name: String,
    val bone: String?,
    val spec: Collider,
    val volume: ColliderVolume,
)

internal val ModelRig.colliders: List<Pair<String?, Collider>>
    get() = allAttachments().mapNotNull { (bone, spec) -> (spec as? Collider)?.let { bone to it } }

fun ModelRig.hasColliders(modes: (ColliderModes) -> Boolean = { true }): Boolean =
    attachments.any { it is Collider && modes(it.modes) } || bones.values.any { bone ->
        bone.attachments.any {
            it is Collider && modes(it.modes)
        }
    }

/**
 * Places every collider of the rig on the current [pose]. [toEntity] carries model space to the
 * world around [origin], the entity's position, which is added last to stay precise far from spawn.
 */
internal fun ModelRig.placeCollidersOnPose(
    pose: Collection<SceneObject>,
    toEntity: Mat4f,
    origin: Vec3,
    modelMatrix: Mat4f? = null,
    alignedScaleMatrix: Mat4f = toEntity,
): List<EntityCollider> {
    val placed = colliders
    if (placed.isEmpty()) return emptyList()

    val nodes = pose.associateBy { it.poseName }
    val onModel = modelMatrix?.let { toEntity.mul(it, MutableMat4f()) } ?: toEntity
    return placed.mapNotNull { (bone, spec) ->
        val holder = if (bone == null) onModel else {
            val node = nodes[bone] ?: return@mapNotNull null
            if (!node.acceptsPose) return@mapNotNull null
            toEntity.mul(node.worldTransform, MutableMat4f())
        }
        EntityCollider(spec.id, bone, spec, spec.place(holder, alignedScaleMatrix, origin))
    }
}

/**
 * Places every enabled [Collider] in this active [SceneObject] branch onto the world
 * around [origin]. [toEntity] transforms scene space to linear world space around [origin].
 *
 * When [includeModelRigs] is false, colliders overlaid from mounted model rigs are skipped so
 * tick-based collider tracks can combine posed models with standalone `SceneObject` colliders without
 * duplicating mounted models.
 */
internal fun SceneObject.placeSceneColliders(
    toEntity: Mat4f,
    origin: Vec3,
    alignedScaleMatrix: Mat4f = toEntity,
    includeModelRigs: Boolean = true,
): List<EntityCollider> {
    if (isRemoved || !isActive) return emptyList()
    val placed = ArrayList<EntityCollider>()
    fun visit(node: SceneObject, modelScale: Mat4f) {
        if (node.isRemoved || !node.isActive) return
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
                if (!includeModelRigs && id in node.rigOverlayComponentIds.orEmpty()) continue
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

/**
 * Collects every enabled [Collider] in this active [SceneObject] branch.
 */
internal fun SceneObject.collectSceneColliderSpecs(
    includeModelRigs: Boolean = true,
): List<Pair<String?, Collider>> {
    if (isRemoved || !isActive) return emptyList()
    val specs = ArrayList<Pair<String?, Collider>>()
    fun visit(node: SceneObject) {
        if (node.isRemoved || !node.isActive) return
        if (node.modelSource == null || node.acceptsPose) {
            val boneName = if (node.modelSource != null) node.poseName else null
            for ((id, component) in node.components) {
                if (component is Collider && node.componentEnabled(id)) {
                    if (!includeModelRigs && id in node.rigOverlayComponentIds.orEmpty()) continue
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
        holder.mul(localMatrix(), MutableMat4f()),
        origin
    )

    val center = holder.transform(offset, 1f, MutableVec3f())
    val scale = toEntity.uniformScale()
    return ColliderBox.aligned(
        origin.add(center.x.toDouble(), center.y.toDouble(), center.z.toDouble()),
        Vec3(size.x * scale / 2.0, size.y * scale / 2.0, size.z * scale / 2.0),
    )
}

/** [fitEntityBox] around the colliders [rig] hangs on [model] standing at rest, placed by [modelMatrix]. */
internal fun fitEntityBox(model: Model, rig: ModelRig, modelMatrix: Mat4f): Pair<Float, Float>? {
    if (!rig.hasColliders()) return null
    val scene = Scene(SceneContext.CLIENT_DATA)
    return scene.use {
        val instance = ModelSceneInstance.create(scene.create("owner"), "model", model)
        fitEntityBox(rig.placeCollidersOnPose(instance.poseNodes, modelMatrix, Vec3.ZERO))
    }
}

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
    MutableMat4f().rotate(hostRotation(host, partialTick)).scale(hostScale(host, partialTick))

/** Where a model node carried by [host] stands in the world: its own transform, then the host's. */
fun resolveNodeWorldTransform(host: Entity, partialTick: Float, local: TrsTransformF? = null): TrsTransformF {
    val hostPosition = hostPosition(host, partialTick).let { Vec3f(it.x.toFloat(), it.y.toFloat(), it.z.toFloat()) }
    val hostRotation = hostRotation(host, partialTick)
    val hostScale = hostScale(host, partialTick)
    if (local == null) return TrsTransformF().setCompositionOf(hostPosition, hostRotation, hostScale)
    val worldTranslation = (local.translation * hostScale).rotateBy(hostRotation) + hostPosition
    val worldRotation = MutableQuatF(hostRotation).mul(local.rotation).norm()
    return TrsTransformF().setCompositionOf(worldTranslation, worldRotation, local.scale * hostScale)
}

/** How the host turns what it carries: a world object turns freely, any other entity with its body's yaw. */
internal fun hostRotation(host: Entity, partialTick: Float): QuatF {
    if (host is WorldObjectEntity) return host.pose(partialTick).rotation.let { QuatF(it.x, it.y, it.z, it.w) }
    val yaw = when (host) {
        is LivingEntity -> Mth.rotLerp(partialTick, host.yBodyRotO, host.yBodyRot)
        else -> Mth.rotLerp(partialTick, host.yRotO, host.yRot)
    }
    return QuatF(hostYawDegrees(yaw).deg, Vec3f.Y_AXIS)
}

/** How the host scales what it carries; only world objects have a scale of their own. */
internal fun hostScale(host: Entity, partialTick: Float): Vec3f {
    if (host !is WorldObjectEntity) return Vec3f.ONES
    return host.pose(partialTick).scale.let { Vec3f(it.x, it.y, it.z) }
}

/** Where the host carries things from. A child world object is placed by its parent, not by its own last two ticks. */
internal fun hostPosition(host: Entity, partialTick: Float): Vec3 {
    if (host is WorldObjectEntity) return host.pose(partialTick).position.let { Vec3(it.x, it.y, it.z) }
    return Vec3(
        Mth.lerp(partialTick.toDouble(), host.xOld, host.x),
        Mth.lerp(partialTick.toDouble(), host.yOld, host.y),
        Mth.lerp(partialTick.toDouble(), host.zOld, host.z),
    )
}

private fun Mat4f.uniformScale(): Float {
    val x = transform(Vec3f.X_AXIS, 0f, MutableVec3f()).length()
    val y = transform(Vec3f.Y_AXIS, 0f, MutableVec3f()).length()
    val z = transform(Vec3f.Z_AXIS, 0f, MutableVec3f()).length()
    return (x + y + z) / 3f
}
