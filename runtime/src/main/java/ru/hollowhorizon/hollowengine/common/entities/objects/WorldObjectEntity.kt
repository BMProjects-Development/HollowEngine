package ru.hollowhorizon.hollowengine.common.entities.objects

import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import net.minecraft.network.syncher.EntityDataSerializers
import net.minecraft.network.syncher.EntityDataAccessor
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.server.level.ServerLevel
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.MoverType
import net.minecraft.world.level.Explosion
import net.minecraft.world.level.Level
import net.minecraft.world.level.entity.EntityInLevelCallback
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.bodyComponent
import ru.hollowhorizon.hollowengine.common.colliders.EntityColliders
import ru.hollowhorizon.hollowengine.common.entities.objects.registry.worldObjectsOrNull
import ru.hollowhorizon.hollowengine.common.network.sendTrackingEntity
import ru.hollowhorizon.hollowengine.common.registry.ModEntities
import ru.hollowhorizon.hollowengine.common.scene.SceneConstraintSolver
import ru.hollowhorizon.hollowengine.common.scene.freePlacement
import ru.hollowhorizon.hollowengine.common.scene.TickSceneMovement
import ru.hollowhorizon.hollowengine.common.scene.hasStagedMotion
import ru.hollowhorizon.hollowengine.common.scene.keepPlacement
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.extractPlacementRotation
import ru.hollowhorizon.hollowengine.common.utils.math.*
import java.util.Optional
import java.util.UUID

/**
 * A thing placed in the world: a decoration, a lamp, a lever. It has no health, AI, gravity or physics and
 * never despawns. Its local transforms, hierarchy, and behaviors live on its [SceneObject] tree.
 */
class WorldObjectEntity(type: EntityType<WorldObjectEntity>, level: Level) : Entity(type, level) {
    constructor(level: Level) : this(ModEntities.OBJECT, level)

    /** Where the entity is moving to on the client, after a position update from the server. */
    private var positionTarget: Vector3d? = null
    private var positionSteps = 0

    private val savedPlacement get() = if (hasStagedMotion) null else AttachmentRegistry.attachmentsOrNull(this)?.sceneOrNull?.freePlacement
    internal val placementPosition: Vec3
        get() = savedPlacement?.position?.let { Vec3(it.x, it.y, it.z) } ?: position()

    internal val constrainedPlacement: Boolean
        get() {
            val scene = AttachmentRegistry.attachmentsOrNull(this)?.sceneOrNull ?: return false
            return SceneConstraintSolver.hasEffectiveConstraint(scene) ||
                    sceneObjectOrNull?.let(SceneConstraintSolver::hasEffectiveConstraint) == true
        }

    internal fun placementChanged() {
        updateFollowLink(null)
        server?.worldObjectsOrNull?.onUpdated(this)
        WorldObjectFavorites.refresh(this)
    }

    /**
     * Until this tick the client shows the position its own editor set and lets the server's answers to it go by:
     * they are older than what is shown, and easing toward them would pull the object back mid-drag.
     */
    private var predictedUntil = -1

    /** Only an unobstructed full-weight constraint can replace network interpolation on screen. */
    internal val acceptedLink: UUID?
        get() = if (tickCount < predictedUntil) null else entityData.get(ACCEPTED_LINK).orElse(null)

    /** Resume network motion at the accepted position, without replaying the last few ticks of the hand. */
    internal fun updateFollowLink(link: UUID?) {
        val previous = entityData.get(ACCEPTED_LINK).orElse(null)
        if (previous == link) return
        entityData.set(ACCEPTED_LINK, Optional.ofNullable(link))
        if (previous != null && !isRemoved) syncPosition()
    }

    private fun syncPosition() = WorldObjectSnapPositionPacket(id, x, y, z).sendTrackingEntity(this)

    private var previousRotation = QuatF.IDENTITY
    internal var placementRotation: QuatF
        get() = entityData.get(ROTATION).let { QuatF(it.x, it.y, it.z, it.w) }
        set(value) {
            entityData.set(ROTATION, Quaternionf(value.x, value.y, value.z, value.w))
        }

    internal fun rotationAt(partialTick: Float): QuatF {
        val rotation = placementRotation
        return if (firstTick || partialTick >= 1f || tickCount < predictedUntil) rotation
            else previousRotation.mix(rotation, partialTick)
    }

    private var shownName: String? = null

    val sceneObjectOrNull: SceneObject?
        get() = AttachmentRegistry.attachmentsOrNull(this)?.sceneObjectOrNull

    val sceneObject: SceneObject
        get() = AttachmentRegistry.attachments(this).sceneObject

    init {
        noPhysics = true
    }

    /** Convert a standalone placement once, leaving authored model transforms alone. */
    internal fun restorePlacement(tag: CompoundTag, root: SceneObject?) {
        if (tag.contains(ORIENTATION) || root == null || root.scene.children.singleOrNull() !== root) return
        root.extractPlacementRotation()?.let { placementRotation = it }
    }

    internal fun placeExtracted(transform: TrsTransformF) {
        placementRotation = transform.rotation
        sceneObject.localTransform.setCompositionOf(transform.translation, QuatF.IDENTITY, transform.scale)
    }

    /** World-space position interpolated [partialTick] of the way into the current tick. */
    fun positionAt(partialTick: Float): Vector3d = Vector3d(
        Mth.lerp(partialTick.toDouble(), xOld, x),
        Mth.lerp(partialTick.toDouble(), yOld, y),
        Mth.lerp(partialTick.toDouble(), zOld, z),
    )

    /** Places this entity directly at ([x], [y], [z]) without client position interpolation. */
    fun snapPosition(x: Double, y: Double, z: Double) {
        if (!level().isClientSide) entityData.set(ACCEPTED_LINK, Optional.empty())
        AttachmentRegistry.attachmentsOrNull(this)?.sceneOrNull?.let { scene ->
            scene.keepPlacement()
            (scene.context.movement as? TickSceneMovement)?.pending = null
        }
        setImmediatePosition(x, y, z)
        if (level().isClientSide) predictedUntil = tickCount + PREDICTION_TICKS
        else server?.worldObjectsOrNull?.onUpdated(this)
    }

    /** Skips interpolation without changing the placement or predicting an editor gesture. */
    internal fun setImmediatePosition(x: Double, y: Double, z: Double) {
        setPos(x, y, z)
        positionSteps = 0
        positionTarget = null
        setOldPosAndRot()
    }

    /** Reset both interpolation histories at a discontinuity in server-authored motion. */
    fun applyPlacementCut(x: Double, y: Double, z: Double, rotation: QuatF) {
        check(level().isClientSide)
        setImmediatePosition(x, y, z)
        previousRotation = rotation
        placementRotation = rotation
        predictedUntil = -1
    }

    fun relocateAndSync(position: Vec3) {
        if (level().isClientSide || !position.x.isFinite() || !position.y.isFinite() || !position.z.isFinite()) return
        val serverLevel = level() as? ServerLevel
        val registry = server?.worldObjectsOrNull
        if (serverLevel != null && registry != null && registry[uuid] != null) {
            val live = registry.teleport(uuid, serverLevel, position) ?: return
            if (!registry.isLoaded(uuid)) return
            live.syncPosition()
        } else {
            snapPosition(position.x, position.y, position.z)
            if (serverLevel != null) syncPosition()
        }
    }

    override fun tick() {
        previousRotation = placementRotation
        if (level().isClientSide) easePosition()
        if (hasStagedMotion) deltaMovement = Vec3.ZERO else drift()
        firstTick = false
    }

    /**
     * What is left of a push: an object whose body lets others move it slides along the ground with the
     * world in the way, and slows to a stop. The server moves it; both sides let the speed die out, so the
     * animator, which reads it, stops walking when the object does.
     */
    private fun drift() {
        val motion = deltaMovement
        if (motion == Vec3.ZERO) return
        if (motion.horizontalDistanceSqr() < MIN_DRIFT * MIN_DRIFT) {
            deltaMovement = Vec3.ZERO
            return
        }
        if (!level().isClientSide) {
            noPhysics = false
            move(MoverType.SELF, Vec3(motion.x, 0.0, motion.z))
            noPhysics = true
        }
        deltaMovement = Vec3(motion.x * DRIFT_FRICTION, 0.0, motion.z * DRIFT_FRICTION)
    }

    /** Moves the drawn position a step toward the one the server sent, the way living entities ease. */
    private fun easePosition() {
        val target = positionTarget
        if (positionSteps > 0 && target != null) {
            val weight = 1.0 / positionSteps
            setPos(x + (target.x - x) * weight, y + (target.y - y) * weight, z + (target.z - z) * weight)
            positionSteps--
        }
    }

    override fun lerpTo(x: Double, y: Double, z: Double, yRot: Float, xRot: Float, steps: Int) {
        if (tickCount < predictedUntil) return
        positionTarget = Vector3d(x, y, z)
        positionSteps = steps
    }

    override fun onSyncedDataUpdated(accessor: EntityDataAccessor<*>) {
        super.onSyncedDataUpdated(accessor)
        val name = customName?.string
        if (name != shownName) {
            shownName = name
            WorldObjects.changed(level())
            if (!level().isClientSide) server?.worldObjectsOrNull?.onUpdated(this)
        }
    }

    /** The components changed, and with them what the scene window shows for this object. */
    fun onComponentsChanged() {
        AttachmentRegistry.attachmentsOrNull(this)?.pruneInvalidRuntime()
        WorldObjects.changed(level())
    }

    override fun setLevelCallback(callback: EntityInLevelCallback) {
        super.setLevelCallback(callback)
        if (callback === EntityInLevelCallback.NULL) {
            WorldObjects.remove(this)
        } else {
            AttachmentRegistry.attachmentsOrNull(this)
            WorldObjects.add(this)
        }
    }

    override fun defineSynchedData(builder: SynchedEntityData.Builder) {
        builder.define(ROTATION, Quaternionf())
        builder.define(ACCEPTED_LINK, Optional.empty())
    }

    /** Met by its colliders, or by its box when the body gives it a size; otherwise the crosshair passes through. */
    override fun isPickable(): Boolean = EntityColliders.hasTargets(this) || bodyComponent?.hasSize == true

    override fun shouldRenderAtSqrDistance(distance: Double): Boolean {
        val reach = RENDER_DISTANCE * getViewScale()
        return distance < reach * reach
    }

    override fun ignoreExplosion(explosion: Explosion): Boolean = true

    override fun isIgnoringBlockTriggers(): Boolean = true

    override fun canChangeDimensions(from: Level, to: Level): Boolean = false

    override fun readAdditionalSaveData(tag: CompoundTag) {
        val values = tag.getList(ORIENTATION, Tag.TAG_FLOAT.toInt())
        if (values.size != 4) return
        val q = QuatF(values.getFloat(0), values.getFloat(1), values.getFloat(2), values.getFloat(3))
        if (q.sqrLength().isFinite() && q.sqrLength() > 1e-12f) placementRotation = q.normed()
    }

    override fun addAdditionalSaveData(tag: CompoundTag) {
        val saved = savedPlacement
        val q = saved?.rotation ?: placementRotation
        tag.put(ORIENTATION, newFloatList(q.x, q.y, q.z, q.w))
        if (!level().isClientSide) {
            saved?.position?.let { tag.put("Pos", newDoubleList(it.x, it.y, it.z)) }
            WorldObjectFavorites.refresh(this)
        }
    }

    override fun remove(reason: RemovalReason) {
        super.remove(reason)
        closeScene()
        if (!level().isClientSide && reason.shouldDestroy()) WorldObjectFavorites.forget(this)
    }

    internal fun closeScene() {
        AttachmentRegistry.attachmentsOrNull(this)?.closeScene()
    }

    companion object {
        private const val ORIENTATION = "SceneOrientation"
        private val ROTATION = SynchedEntityData.defineId(WorldObjectEntity::class.java, EntityDataSerializers.QUATERNION)
        private val ACCEPTED_LINK = SynchedEntityData.defineId(WorldObjectEntity::class.java, EntityDataSerializers.OPTIONAL_UUID)

        /** How long the client trusts its own editor over the server: a second covers the answer even on a slow connection. */
        private const val PREDICTION_TICKS = 20

        /** In blocks; far enough for a decoration to stay in view across its tracking range. */
        private const val RENDER_DISTANCE = 160.0

        /** Share of a push kept from one tick to the next, about what ground friction leaves a walking mob. */
        private const val DRIFT_FRICTION = 0.6

        /** Blocks per tick below which a sliding object counts as stopped. */
        private const val MIN_DRIFT = 0.003
    }
}
