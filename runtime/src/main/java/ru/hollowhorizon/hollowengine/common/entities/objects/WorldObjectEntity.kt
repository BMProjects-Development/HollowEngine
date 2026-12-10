package ru.hollowhorizon.hollowengine.common.entities.objects

import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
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
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.bodyComponent
import ru.hollowhorizon.hollowengine.common.colliders.EntityColliders
import ru.hollowhorizon.hollowengine.common.entities.objects.registry.worldObjectsOrNull
import ru.hollowhorizon.hollowengine.common.network.sendTrackingEntity
import ru.hollowhorizon.hollowengine.common.registry.ModEntities
import ru.hollowhorizon.hollowengine.common.scene.ChildOf
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.SceneTreeData
import ru.hollowhorizon.hollowengine.common.scene.copyValidatedPoseTo
import ru.hollowhorizon.hollowengine.common.utils.math.*
import java.util.UUID
import kotlin.math.abs

/**
 * A thing placed in the world: a decoration, a lamp, a lever. It has no health, AI, gravity or physics and
 * never despawns; its orientation, scale, hierarchy, and behaviors live on its [SceneObject] tree.
 */
class WorldObjectEntity(type: EntityType<WorldObjectEntity>, level: Level) : Entity(type, level) {
    constructor(level: Level) : this(ModEntities.OBJECT, level)

    /** Where the entity is moving to on the client, after a position update from the server. */
    private var positionTarget: Vector3d? = null
    private var positionSteps = 0

    /**
     * Until this tick the client shows the position its own editor set and lets the server's answers to it go by:
     * they are older than what is shown, and easing toward them would pull the object back mid-drag.
     */
    private var predictedUntil = -1

    private var shownName: String? = null
    private var pendingLegacyTransform: TrsTransformF? = null

    val sceneObjectOrNull: SceneObject?
        get() = AttachmentRegistry.attachmentsOrNull(this)?.sceneObjectOrNull

    val sceneObject: SceneObject
        get() = AttachmentRegistry.attachments(this).sceneObject

    init {
        noPhysics = true
    }

    /** World-space position interpolated [partialTick] of the way into the current tick. */
    fun positionAt(partialTick: Float): Vector3d = Vector3d(
        Mth.lerp(partialTick.toDouble(), xOld, x),
        Mth.lerp(partialTick.toDouble(), yOld, y),
        Mth.lerp(partialTick.toDouble(), zOld, z),
    )

    /** Places this entity directly at ([x], [y], [z]) without client position interpolation. */
    fun snapPosition(x: Double, y: Double, z: Double) {
        setPos(x, y, z)
        positionSteps = 0
        positionTarget = null
        setOldPosAndRot()
        if (level().isClientSide) predictedUntil = tickCount + PREDICTION_TICKS
        else server?.worldObjectsOrNull?.onUpdated(this)
    }

    /** Applies a server-authoritative snap on the client without locking out subsequent server updates. */
    internal fun applyServerSnap(x: Double, y: Double, z: Double) {
        setPos(x, y, z)
        positionSteps = 0
        positionTarget = null
        setOldPosAndRot()
    }

    fun relocateAndSync(position: Vec3) {
        if (level().isClientSide || !position.x.isFinite() || !position.y.isFinite() || !position.z.isFinite()) return
        val serverLevel = level() as? ServerLevel
        val registry = server?.worldObjectsOrNull
        if (serverLevel != null && registry != null && registry[uuid] != null) {
            registry.teleport(uuid, serverLevel, position)
            val live = registry.loadedEntity(uuid) ?: return
            WorldObjectSnapPositionPacket(live.id, live.x, live.y, live.z).sendTrackingEntity(live)
        } else {
            snapPosition(position.x, position.y, position.z)
            if (serverLevel != null) {
                WorldObjectSnapPositionPacket(id, x, y, z).sendTrackingEntity(this)
            }
        }
    }

    override fun tick() {
        if (level().isClientSide) {
            easePosition()
        } else {
            followExternalChildOfTarget()
        }
        drift()
        firstTick = false
    }

    private fun followExternalChildOfTarget() {
        val serverLevel = level() as? ServerLevel ?: return
        val root = sceneObjectOrNull ?: return
        if (!root.isActive) return
        val targetOwnerId = lastActiveExternalChildOfOwner(root) ?: return
        if (targetOwnerId == uuid) return
        val targetEntity = serverLevel.getEntity(targetOwnerId)?.takeUnless { it.isRemoved } ?: return
        val targetPos = targetEntity.position()
        if (chunkPosition() == targetEntity.chunkPosition() &&
            position().distanceToSqr(targetPos) <= FOLLOW_SYNC_DISTANCE_SQR
        ) {
            return
        }
        snapPosition(targetPos.x, targetPos.y, targetPos.z)
    }

    private fun lastActiveExternalChildOfOwner(root: SceneObject): UUID? {
        var last: ChildOf? = null
        for ((id, component) in root.components) {
            if (component is ChildOf && root.componentEnabled(id) && component.target != null) {
                last = component
            }
        }
        return last?.target?.owner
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

    override fun defineSynchedData(builder: SynchedEntityData.Builder) = Unit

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
        val data = tag.getCompound(SAVE_KEY)
        val hasLegacyParent = data.hasUUID("Parent")
        val rotation =
            (if (hasLegacyParent) data.readRotation("WorldRotation") else null) ?: data.readRotation("Rotation")
        val scale = (if (hasLegacyParent) data.readVector("WorldScale") else null) ?: data.readVector("Scale")
        val legacy = buildLegacyTransform(rotation, scale)
        pendingLegacyTransform = legacy
        if (legacy != null) composeLegacyTransform(sceneObject, legacy)
        if (data.contains(LEGACY_SCENE_COMPONENTS_KEY, Tag.TAG_COMPOUND.toInt())) {
            val legacyComponents = data.getCompound(LEGACY_SCENE_COMPONENTS_KEY)
            if (!legacyComponents.isEmpty) SceneTreeData.apply(sceneObject, legacyComponents, syncOnly = false)
        }
    }

    internal fun applyPendingLegacyTransform(root: SceneObject) {
        val legacy = pendingLegacyTransform ?: return
        pendingLegacyTransform = null
        composeLegacyTransform(root, legacy)
    }

    internal fun clearPendingLegacyTransform() {
        pendingLegacyTransform = null
    }

    override fun addAdditionalSaveData(tag: CompoundTag) {
        if (!level().isClientSide) {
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

    private fun buildLegacyTransform(rotation: QuatF?, scale: Vec3f?): TrsTransformF? {
        val rot = rotation ?: QuatF.IDENTITY
        val scl = scale ?: Vec3f.ONES
        if (rot == QuatF.IDENTITY && scl == Vec3f.ONES) return null
        return TrsTransformF().setCompositionOf(Vec3f.ZERO, rot, scl).copyValidatedPoseTo(TrsTransformF())
    }

    private fun composeLegacyTransform(root: SceneObject, legacy: TrsTransformF) {
        val combined = MutableMat4f().set(legacy.matrixF).mul(root.localTransform.matrixF)
        val translation = MutableVec3f()
        val rotation = MutableQuatF()
        val scale = MutableVec3f()
        combined.decompose(translation, rotation, scale)
        val normalizedQuat = rotation.let { q ->
            val lenSq = q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w
            if (!lenSq.isFinite() || lenSq <= 1.0e-12f) QuatF.IDENTITY else q.normed()
        }
        val safeScale = Vec3f(sanitizeScale(scale.x), sanitizeScale(scale.y), sanitizeScale(scale.z))
        TrsTransformF().setCompositionOf(Vec3f(translation), normalizedQuat, safeScale)
            .copyValidatedPoseTo(root.persistedTransform)
    }

    private fun sanitizeScale(value: Float): Float =
        if (!value.isFinite() || abs(value) < SceneBranchTransfer.MIN_SCALE) SceneBranchTransfer.MIN_SCALE else value

    private fun CompoundTag.readVector(key: String): Vec3f? {
        val list = floats(key, 3) ?: return null
        return Vec3f(list.getFloat(0), list.getFloat(1), list.getFloat(2))
    }

    private fun CompoundTag.readRotation(key: String): QuatF? {
        val list = floats(key, 4) ?: return null
        val q = MutableQuatF(list.getFloat(0), list.getFloat(1), list.getFloat(2), list.getFloat(3))
        val lenSq = q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w
        if (!lenSq.isFinite() || lenSq <= 1.0e-12f) return QuatF.IDENTITY
        return q.normed()
    }

    private fun CompoundTag.floats(key: String, size: Int): ListTag? =
        getList(key, Tag.TAG_FLOAT.toInt()).takeIf { it.size == size }

    companion object {
        private const val SAVE_KEY = "HollowObject"
        private const val LEGACY_SCENE_COMPONENTS_KEY = "SceneComponents"

        /** How long the client trusts its own editor over the server: a second covers the answer even on a slow connection. */
        private const val PREDICTION_TICKS = 20

        /** How far an externally `ChildOf`-attached root may lag behind its target before syncing physical position. */
        private const val FOLLOW_SYNC_DISTANCE_SQR = 0.25

        /** In blocks; far enough for a decoration to stay in view across its tracking range. */
        private const val RENDER_DISTANCE = 160.0

        /** Share of a push kept from one tick to the next, about what ground friction leaves a walking mob. */
        private const val DRIFT_FRICTION = 0.6

        /** Blocks per tick below which a sliding object counts as stopped. */
        private const val MIN_DRIFT = 0.003
    }
}
