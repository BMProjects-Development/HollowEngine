package ru.hollowhorizon.hollowengine.common.entities.objects

import kotlinx.serialization.Serializable
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.Registries
import net.minecraft.nbt.Tag
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceKey
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.client.editor.WorldHistory
import ru.hollowhorizon.hollowengine.client.editor.WorldObjectEditing
import ru.hollowhorizon.hollowengine.client.ui.ide.WorldObjectScene
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.scene
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObject
import ru.hollowhorizon.hollowengine.common.scene.PrefabOwner
import ru.hollowhorizon.hollowengine.common.scene.placementRoot
import ru.hollowhorizon.hollowengine.common.attachments.editor.canEditEntities
import ru.hollowhorizon.hollowengine.common.attachments.sync.EntityStateSync
import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneSyncUpdate
import ru.hollowhorizon.hollowengine.common.entities.objects.registry.ServerWorldObjects
import ru.hollowhorizon.hollowengine.common.entities.objects.registry.worldObjects
import ru.hollowhorizon.hollowengine.common.entities.objects.registry.worldObjectsOrNull
import ru.hollowhorizon.hollowengine.common.network.HollowPacket
import ru.hollowhorizon.hollowengine.common.network.HollowPacketHandler
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldData
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldVariant
import ru.hollowhorizon.hollowengine.common.scene.SceneEdit
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.applyTo
import ru.hollowhorizon.hollowengine.common.scene.copyValidatedPoseTo
import ru.hollowhorizon.hollowengine.common.utils.literal
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForVec3
import java.util.*

/** Places a client-authored prefab into the player's level. */
@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class SpawnPrefabPacket(
    val prefab: ScenePrefab,
    val position: @Serializable(ForVec3::class) Vec3,
    val name: String? = null,
) : HollowPacket {
    override fun handle(player: Player) {
        if (player !is ServerPlayer || !player.canEditEntities()) return
        if (!position.x.isFinite() || !position.y.isFinite() || !position.z.isFinite()) return
        val level = player.serverLevel()
        if (!level.isInWorldBounds(BlockPos.containing(position))) return
        val created = WorldObjectEntity(level)
        created.moveTo(position.x, position.y, position.z, 0f, 0f)
        if (runCatching {
                if (prefab.ownerType == PrefabOwner.SCENE) SceneWorldVariant.spawn(created.scene, prefab)
                else SceneWorldVariant.spawn(created.sceneObject, prefab)
            }.isFailure) {
            created.closeScene()
            player.displayClientMessage(
                Component.translatable("hollowengine.gui.ide.objects.prefab_spawn_failed"), true
            )
            return
        }
        name?.takeIf(String::isNotBlank)?.let { created.customName = it.literal }
        level.server.worldObjects.spawn(created)
        if (level.server.worldObjects.isLoaded(created.uuid)) {
            WorldObjectSpawnedPacket(created.id).send(player)
        }
    }
}

@HollowPacketHandler(HollowPacketHandler.Direction.TO_CLIENT)
@Serializable
class WorldObjectSpawnedPacket(val entityId: Int) : HollowPacket {
    override fun handle(player: Player) = WorldObjectEditing.select(entityId)
}

/** Snaps a world object directly to ([x], [y], [z]) on tracking clients without vanilla 3-tick easing. */
@HollowPacketHandler(HollowPacketHandler.Direction.TO_CLIENT)
@Serializable
class WorldObjectSnapPositionPacket(
    val entityId: Int,
    val x: Double,
    val y: Double,
    val z: Double,
) : HollowPacket {
    override fun handle(player: Player) {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return
        player.level().worldObject(entityId)?.setImmediatePosition(x, y, z)
    }
}

/** Applies the same operation used by the scene editor, against the current server target. */
@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class EditWorldScenePacket(
    val entityId: Int,
    val entityUuid: @Serializable(ForUuid::class) UUID,
    val edit: SceneEdit,
    val operation: @Serializable(ForUuid::class) UUID? = null,
    val restore: Boolean = false,
    val sequence: Int = 0,
) : HollowPacket {
    override fun handle(player: Player) {
        if (player !is ServerPlayer || !player.canEditEntities()) return
        val entity = player.level().getEntity(entityId) ?: return
        if (entity.isRemoved || entity.uuid != entityUuid) return
        val scene = entity.scene
        if (runCatching {
                if (edit.target.isScene) !restore && SceneWorldVariant.edit(scene, edit, syncOnly = true)
                else {
                    val root = scene.resolve(edit.target)?.placementRoot() ?: return@runCatching false
                    WorldSceneUndo.apply(player, entityUuid, root, edit, operation, restore)
                }
            }.getOrDefault(false)) {
            EntityStateSync.markDirty(entity)
            if (entity is WorldObjectEntity) entity.onComponentsChanged()
            if (sequence > 0) {
                WorldSceneEditAckPacket(
                    entityId,
                    entityUuid,
                    sequence,
                    AttachmentRegistry.attachments(entity).sceneRevision,
                ).send(player)
            }
        } else {
            WorldSceneEditRejectedPacket(
                entityId,
                entityUuid,
                checkNotNull(AttachmentRegistry.attachments(entity).sceneBaseline()),
                edit,
                sequence,
                AttachmentRegistry.attachments(entity).sceneRevision,
            ).send(player)
        }
    }
}

/** Confirms that an optimistic scene edit was applied at [serverRevision] so stale snapshots are ignored. */
@HollowPacketHandler(HollowPacketHandler.Direction.TO_CLIENT)
@Serializable
class WorldSceneEditAckPacket(
    val entityId: Int,
    val entityUuid: @Serializable(ForUuid::class) UUID,
    val sequence: Int,
    val serverRevision: Int,
) : HollowPacket {
    override fun handle(player: Player) {
        val entity = player.level().getEntity(entityId) ?: return
        if (entity.uuid != entityUuid || entity.isRemoved) return
        AttachmentRegistry.attachments(entity).acknowledgeSceneEdit(sequence, serverRevision)
    }
}

/** Reconciles an optimistic edit whose target no longer matched the server. */
@HollowPacketHandler(HollowPacketHandler.Direction.TO_CLIENT)
@Serializable
class WorldSceneEditRejectedPacket(
    val entityId: Int,
    val entityUuid: @Serializable(ForUuid::class) UUID,
    val state: SceneSyncUpdate,
    val rejected: SceneEdit? = null,
    val sequence: Int = 0,
    val serverRevision: Int = 0,
) : HollowPacket {
    override fun handle(player: Player) {
        val entity = player.level().getEntity(entityId) ?: return
        if (entity.uuid != entityUuid || entity.isRemoved) return
        val attachments = AttachmentRegistry.attachments(entity)
        if (!attachments.rejectSceneEdit(sequence, serverRevision)) return
        rejected?.let { edit -> runCatching { edit.inverse().applyTo(entity.scene, syncOnly = true) } }
        attachments.applySceneUpdate(state)
        WorldHistory.forget(entityId)
        WorldObjectEditing.sceneEditRejected()
    }
}

/** Places a world object at ([x], [y], [z]) and updates its root scene local transform. */
@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class WorldObjectPosePacket(
    val entityId: Int,
    val x: Double,
    val y: Double,
    val z: Double,
    val rotation: List<Float>,
    val orientation: List<Float>,
    val scale: List<Float>,
    val translation: List<Float> = listOf(0f, 0f, 0f),
    val sequence: Int = 0,
) : HollowPacket {
    override fun handle(player: Player) {
        val serverPlayer = player as? ServerPlayer ?: return
        if (!serverPlayer.canEditEntities() || rotation.size != 4 || orientation.size != 4 || scale.size != 3 || translation.size != 3) return
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return
        val target = serverPlayer.level().worldObject(entityId) ?: return
        if (target.constrainedPlacement) return
        fun validated(values: List<Float>): QuatF? {
            val q = QuatF(values[0], values[1], values[2], values[3])
            return q.takeIf { it.sqrLength().isFinite() && it.sqrLength() > 1e-12f }?.normed()
        }
        val hostRotation = validated(orientation) ?: return
        val quat = validated(rotation) ?: return
        val scl = Vec3f(scale[0], scale[1], scale[2])
        val tr = Vec3f(translation[0], translation[1], translation[2])
        val transform = TrsTransformF().setCompositionOf(tr, quat, scl).copyValidatedPoseTo(TrsTransformF()) ?: return
        target.placementRotation = hostRotation
        target.snapPosition(x, y, z)
        target.sceneObjectOrNull?.localTransform?.set(transform)
        EntityStateSync.markDirty(target)
        target.onComponentsChanged()
        if (sequence > 0) {
            WorldSceneEditAckPacket(
                target.id,
                target.uuid,
                sequence,
                AttachmentRegistry.attachments(target).sceneRevision,
            ).send(serverPlayer)
        }
    }
}

@Serializable
enum class WorldBranchOpKind {
    TRANSFER, EXTRACT,
}

/** Transfers a real authored [SceneObject] branch from [sourceEntityUuid] under [targetParent] of [targetEntityUuid]. */
@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class TransferWorldSceneBranchPacket(
    val operationId: @Serializable(ForUuid::class) UUID,
    val sourceEntityId: Int,
    val sourceEntityUuid: @Serializable(ForUuid::class) UUID,
    val branchAddress: SceneAddress,
    val targetEntityId: Int,
    val targetEntityUuid: @Serializable(ForUuid::class) UUID,
    val targetParent: SceneAddress,
) : HollowPacket {
    override fun handle(player: Player) {
        if (player !is ServerPlayer || !player.canEditEntities()) return
        val level = player.level()
        val source =
            level.worldObject(sourceEntityId)?.takeIf { !it.isRemoved && it.uuid == sourceEntityUuid } ?: return
        val target =
            level.worldObject(targetEntityId)?.takeIf { !it.isRemoved && it.uuid == targetEntityUuid } ?: return
        if (source === target) return
        val outcome = WorldSceneUndo.transfer(player, operationId, source, branchAddress, target, targetParent) ?: return
        WorldBranchOpResultPacket(
            operationId = operationId,
            kind = outcome.kind,
            sourceEntityId = outcome.sourceEntityId,
            targetEntityId = outcome.targetEntityId,
            targetEntityUuid = outcome.targetEntityUuid,
            selectedBranch = outcome.selectedBranch,
            recordHistory = true,
        ).send(player)
    }
}

/** Extracts a real authored [SceneObject] branch from [sourceEntityUuid] into a standalone [WorldObjectEntity]. */
@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class ExtractWorldSceneBranchPacket(
    val operationId: @Serializable(ForUuid::class) UUID,
    val sourceEntityId: Int,
    val sourceEntityUuid: @Serializable(ForUuid::class) UUID,
    val branchAddress: SceneAddress,
) : HollowPacket {
    override fun handle(player: Player) {
        if (player !is ServerPlayer || !player.canEditEntities()) return
        val source = player.level().worldObject(sourceEntityId)?.takeIf { !it.isRemoved && it.uuid == sourceEntityUuid }
            ?: return
        val outcome = WorldSceneUndo.extract(player, operationId, source, branchAddress) ?: return
        WorldBranchOpResultPacket(
            operationId = operationId,
            kind = outcome.kind,
            sourceEntityId = outcome.sourceEntityId,
            targetEntityId = outcome.targetEntityId,
            targetEntityUuid = outcome.targetEntityUuid,
            selectedBranch = outcome.selectedBranch,
            selectExtractedEntity = true,
            recordHistory = true,
        ).send(player)
    }
}

/** Reverses or re-applies a cross-entity branch operation previously stored under [operationId]. */
@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class UndoWorldBranchOpPacket(
    val operationId: @Serializable(ForUuid::class) UUID,
    val redo: Boolean,
) : HollowPacket {
    override fun handle(player: Player) {
        if (player !is ServerPlayer || !player.canEditEntities()) return
        val outcome = WorldSceneUndo.applyBranchOp(player, operationId, redo) ?: return
        WorldBranchOpResultPacket(
            operationId = operationId,
            kind = outcome.kind,
            sourceEntityId = outcome.sourceEntityId,
            targetEntityId = outcome.targetEntityId,
            targetEntityUuid = outcome.targetEntityUuid,
            selectedBranch = outcome.selectedBranch,
            selectExtractedEntity = outcome.kind == WorldBranchOpKind.EXTRACT && redo,
            recordHistory = false,
        ).send(player)
    }
}

@HollowPacketHandler(HollowPacketHandler.Direction.TO_CLIENT)
@Serializable
class WorldBranchOpResultPacket(
    val operationId: @Serializable(ForUuid::class) UUID,
    val kind: WorldBranchOpKind,
    val sourceEntityId: Int,
    val targetEntityId: Int,
    val targetEntityUuid: @Serializable(ForUuid::class) UUID,
    val selectedBranch: SceneAddress? = null,
    val selectExtractedEntity: Boolean = false,
    val recordHistory: Boolean = true,
) : HollowPacket {
    override fun handle(player: Player) = WorldObjectEditing.onBranchOpResult(this)
}

/** Removes the requested world objects. */
@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class RemoveWorldObjectsPacket(val entityIds: List<Int>) : HollowPacket {
    override fun handle(player: Player) {
        if (!player.canEditEntities()) return
        entityIds.forEach { id ->
            player.level().worldObject(id)?.remove(Entity.RemovalReason.DISCARDED)
        }
    }
}

private fun Level.worldObject(id: Int): WorldObjectEntity? = getEntity(id) as? WorldObjectEntity

/** Copies a world object in place and selects the copy for the player. */
@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class DuplicateWorldObjectPacket(val entityId: Int) : HollowPacket {
    override fun handle(player: Player) {
        if (!player.canEditEntities()) return
        val source = player.level().worldObject(entityId) ?: return
        val copy = duplicate(source) ?: return
        WorldObjectSpawnedPacket(copy.id).send(player as? ServerPlayer ?: return)
    }

    /** A new placement of the same resource, starting with its authored defaults. */
    private fun duplicate(source: WorldObjectEntity): WorldObjectEntity? {
        val level = source.level() as? ServerLevel ?: return null
        val tag = ServerWorldObjects.saveEntity(source)
        val copyUuid = UUID.randomUUID()
        tag.putUUID("UUID", copyUuid)
        if (tag.contains("HollowEngine", Tag.TAG_COMPOUND.toInt())) {
            val engineTag = tag.getCompound("HollowEngine")
            if (engineTag.contains("scene", Tag.TAG_COMPOUND.toInt())) {
                SceneWorldData.duplicate(engineTag.getCompound("scene"))
            }
        }
        val copy = EntityType.create(tag, level).orElse(null) as? WorldObjectEntity ?: return null
        level.server.worldObjects.spawn(copy)
        return copy.takeIf { level.server.worldObjects.isLoaded(copy.uuid) }
    }
}

/** Takes the player to an object, loaded or only bookmarked, a few steps off and facing it. */
@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class GoToWorldObjectPacket(val uuid: @Serializable(ForUuid::class) UUID) : HollowPacket {
    override fun handle(player: Player) {
        if (!player.canEditEntities()) return
        val traveler = player as? ServerPlayer ?: return
        val server = traveler.server
        val index = server.worldObjectsOrNull
        val loaded = index?.loadedEntity(uuid)
            ?: server.allLevels.firstNotNullOfOrNull { it.getEntity(uuid) as? WorldObjectEntity }
        val (level, target) = if (loaded != null) {
            loaded.level() as ServerLevel to loaded.position()
        } else {
            val indexed = index?.record(uuid)
            if (indexed != null) {
                val level = server.getLevel(indexed.dimension) ?: return
                level to indexed.position
            } else {
                val favorite = WorldObjectFavorites.of(server)[uuid] ?: return
                val dimension = ResourceLocation.tryParse(favorite.dimension) ?: return
                val level = server.getLevel(ResourceKey.create(Registries.DIMENSION, dimension)) ?: return
                level to Vec3(favorite.x, favorite.y, favorite.z)
            }
        }

        val heading =
            traveler.lookAngle.multiply(1.0, 0.0, 1.0).takeIf { it.lengthSqr() > 1.0e-4 }?.normalize() ?: Vec3(
                0.0, 0.0, 1.0
            )
        val standAt = target.subtract(heading.scale(STAND_OFF)).add(0.0, 1.0, 0.0)
        val look = target.subtract(standAt)
        val yaw = (Mth.atan2(look.z, look.x) * Mth.RAD_TO_DEG).toFloat() - 90f
        val pitch = (-Mth.atan2(look.y, look.horizontalDistance()) * Mth.RAD_TO_DEG).toFloat()
        traveler.teleportTo(level, standAt.x, standAt.y, standAt.z, yaw, pitch)
    }

    companion object {
        /** How far from the object the player stands, in blocks. */
        const val STAND_OFF = 4.0
    }
}

@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class SetWorldObjectFavoritePacket(val uuid: @Serializable(ForUuid::class) UUID, val favorite: Boolean) : HollowPacket {
    override fun handle(player: Player) {
        if (!player.canEditEntities()) return
        val server = player.server ?: return
        if (!favorite) {
            WorldObjectFavorites.remove(server, uuid)
            return
        }
        val index = server.worldObjectsOrNull
        val target = index?.loadedEntity(uuid)
            ?: server.allLevels.firstNotNullOfOrNull { it.getEntity(uuid) as? WorldObjectEntity }
        if (target != null) {
            WorldObjectFavorites.add(target)
        } else {
            val record = index?.record(uuid) ?: return
            WorldObjectFavorites.add(server, record)
        }
    }
}

@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class RequestWorldObjectFavoritesPacket : HollowPacket {
    override fun handle(player: Player) {
        if (!player.canEditEntities()) return
        val server = player.server ?: return
        WorldObjectFavoritesPacket(WorldObjectFavorites.of(server).all).send(player as? ServerPlayer ?: return)
    }
}

@HollowPacketHandler(HollowPacketHandler.Direction.TO_CLIENT)
@Serializable
class WorldObjectFavoritesPacket(val favorites: List<WorldObjectFavorite>) : HollowPacket {
    override fun handle(player: Player) = WorldObjectEditing.acceptFavorites(favorites)
}

/** Looks up [uuid] in the server's world-object index without loading chunks and returns real metadata or not-found. */
@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class LookupWorldObjectPacket(
    val uuid: @Serializable(ForUuid::class) UUID,
    val requestId: Int = 0,
) : HollowPacket {
    override fun handle(player: Player) {
        if (!player.canEditEntities()) return
        val serverPlayer = player as? ServerPlayer ?: return
        val server = serverPlayer.server
        val record = server.worldObjectsOrNull?.record(uuid)
        if (record != null) {
            WorldObjectLookupResultPacket(
                uuid = uuid,
                requestId = requestId,
                found = true,
                name = record.name,
                dimension = record.dimension.location().toString(),
            ).send(serverPlayer)
            return
        }
        val favorite = WorldObjectFavorites.of(server)[uuid]
        if (favorite != null) {
            WorldObjectLookupResultPacket(
                uuid = uuid,
                requestId = requestId,
                found = true,
                name = favorite.name,
                dimension = favorite.dimension,
            ).send(serverPlayer)
            return
        }
        WorldObjectLookupResultPacket(uuid = uuid, requestId = requestId, found = false).send(serverPlayer)
    }
}

@HollowPacketHandler(HollowPacketHandler.Direction.TO_CLIENT)
@Serializable
class WorldObjectLookupResultPacket(
    val uuid: @Serializable(ForUuid::class) UUID,
    val requestId: Int = 0,
    val found: Boolean,
    val name: String = "",
    val dimension: String = "",
) : HollowPacket {
    override fun handle(player: Player) {
        WorldObjectScene.acceptLookup(uuid, requestId, found, name, dimension)
    }
}
