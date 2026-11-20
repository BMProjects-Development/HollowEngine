package ru.hollowhorizon.hollowengine.common.entities.objects

import kotlinx.serialization.Serializable
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.Registries
import net.minecraft.nbt.CompoundTag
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
import org.joml.Quaternionf
import org.joml.Vector3d
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.editor.WorldHistory
import ru.hollowhorizon.hollowengine.client.editor.WorldObjectEditing
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.editor.canEditEntities
import ru.hollowhorizon.hollowengine.common.attachments.sync.EntityStateSync
import ru.hollowhorizon.hollowengine.common.models.ServerSceneModels
import ru.hollowhorizon.hollowengine.common.network.HollowPacket
import ru.hollowhorizon.hollowengine.common.network.HollowPacketHandler
import ru.hollowhorizon.hollowengine.common.scene.SceneEdit
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.SceneTreeData
import ru.hollowhorizon.hollowengine.common.scene.applyTo
import ru.hollowhorizon.hollowengine.common.utils.literal
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForCompoundNBT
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
    val parentUuid: @Serializable(ForUuid::class) UUID? = null,
) : HollowPacket {
    override fun handle(player: Player) {
        if (player !is ServerPlayer || !player.canEditEntities()) return
        if (!position.x.isFinite() || !position.y.isFinite() || !position.z.isFinite()) return
        val level = player.serverLevel()
        if (!level.isInWorldBounds(BlockPos.containing(position))) return
        val parent =
            parentUuid?.let { WorldObjects.find(level, it)?.takeUnless(WorldObjectEntity::isRemoved) ?: return }
        val created = WorldObjectEntity(level)
        created.moveTo(position.x, position.y, position.z, 0f, 0f)
        if (runCatching { prefab.applyTo(created.sceneObject, syncOnly = true) }.isFailure) {
            created.closeScene()
            player.displayClientMessage(
                Component.translatable("hollowengine.gui.ide.objects.prefab_spawn_failed"),
                true
            )
            return
        }
        name?.takeIf(String::isNotBlank)?.let { created.customName = it.literal }
        if (!level.addFreshEntity(created)) {
            created.closeScene()
            return
        }
        parent?.let(created::setParent)
        WorldObjectSpawnedPacket(created.id).send(player)
    }
}

@HollowPacketHandler(HollowPacketHandler.Direction.TO_CLIENT)
@Serializable
class WorldObjectSpawnedPacket(val entityId: Int) : HollowPacket {
    override fun handle(player: Player) = WorldObjectEditing.select(entityId)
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
        val root =
            if (entity is WorldObjectEntity) entity.sceneObject else AttachmentRegistry.attachments(entity).modelNode
        if (runCatching {
                ServerSceneModels.prepare(entity, root, edit.target)
                if (edit is SceneEdit.Move) ServerSceneModels.prepare(entity, root, edit.after)
                val applied = WorldSceneUndo.apply(player, entityUuid, root, edit, operation, restore)
                if (applied) ServerSceneModels.pruneStaleMounts(entity, root)
                applied
            }.getOrDefault(false)) {
            if (entity is WorldObjectEntity) {
                entity.onComponentsChanged()
                if (sequence > 0) {
                    WorldSceneEditAckPacket(entityId, entityUuid, sequence, root.scene.revision).send(player)
                }
            } else {
                EntityStateSync.markDirty(entity)
            }
        } else {
            WorldSceneEditRejectedPacket(
                entityId,
                entityUuid,
                SceneTreeData.writeNode(root, syncOnly = true),
                edit,
                sequence,
                root.scene.revision,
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
        val entity = player.level().getEntity(entityId) as? WorldObjectEntity ?: return
        if (entity.uuid != entityUuid || entity.isRemoved) return
        entity.acknowledgeSceneEdit(sequence, serverRevision)
    }
}

/** Reconciles an optimistic edit whose target no longer matched the server. */
@HollowPacketHandler(HollowPacketHandler.Direction.TO_CLIENT)
@Serializable
class WorldSceneEditRejectedPacket(
    val entityId: Int,
    val entityUuid: @Serializable(ForUuid::class) UUID,
    val state: @Serializable(ForCompoundNBT::class) CompoundTag,
    val rejected: SceneEdit? = null,
    val sequence: Int = 0,
    val serverRevision: Int = 0,
) : HollowPacket {
    override fun handle(player: Player) {
        val entity = player.level().getEntity(entityId) ?: return
        if (entity.uuid != entityUuid || entity.isRemoved) return
        if (entity is WorldObjectEntity && !entity.rejectSceneEdit(sequence, serverRevision)) return
        val root =
            if (entity is WorldObjectEntity) entity.sceneObject else AttachmentRegistry.attachments(entity).modelNode
        rejected?.let { edit -> runCatching { edit.inverse().applyTo(root, syncOnly = true) } }
        if (entity is WorldObjectEntity) entity.applySceneState(state)
        else AttachmentRegistry.attachments(entity).applyModelScene(state, syncOnly = true)
        WorldHistory.forget(entityId)
        WorldObjectEditing.sceneEditRejected()
    }
}

/** Puts an object where the editor dragged it, in world space; the object keeps its parent. */
@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class WorldObjectPosePacket(
    val entityId: Int,
    val x: Double,
    val y: Double,
    val z: Double,
    val rotation: List<Float>,
    val scale: List<Float>,
) : HollowPacket {
    constructor(entityId: Int, pose: ObjectPose) : this(
        entityId,
        pose.position.x, pose.position.y, pose.position.z,
        pose.rotation.let { listOf(it.x, it.y, it.z, it.w) },
        pose.scale.let { listOf(it.x, it.y, it.z) },
    )

    override fun handle(player: Player) {
        if (!player.canEditEntities() || rotation.size != 4 || scale.size != 3) return
        val target = player.level().worldObject(entityId) ?: return
        target.setWorldPose(
            ObjectPose(
                position = Vector3d(x, y, z),
                rotation = Quaternionf(rotation[0], rotation[1], rotation[2], rotation[3]).normalize(),
                scale = Vector3f(scale[0], scale[1], scale[2]),
            )
        )
    }
}

/** Moves an object under another one, or out to the world when [parentId] is null, leaving it where it is. */
@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class WorldObjectParentPacket(val entityId: Int, val parentId: Int? = null) : HollowPacket {
    override fun handle(player: Player) {
        if (!player.canEditEntities()) return
        val level = player.level()
        val target = level.worldObject(entityId) ?: return
        val parent = parentId?.let { level.worldObject(it) ?: return }
        target.setParent(parent)
    }
}

/** Removes objects together with everything under them. */
@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class RemoveWorldObjectsPacket(val entityIds: List<Int>) : HollowPacket {
    override fun handle(player: Player) {
        if (!player.canEditEntities()) return
        entityIds.forEach { id ->
            player.level().worldObject(id)?.subtree()?.asReversed()
                ?.forEach { it.remove(Entity.RemovalReason.DISCARDED) }
        }
    }
}

private fun Level.worldObject(id: Int): WorldObjectEntity? = getEntity(id) as? WorldObjectEntity

/** Copies an object with everything under it, in place, and selects the copy for the player. */
@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class DuplicateWorldObjectPacket(val entityId: Int) : HollowPacket {
    override fun handle(player: Player) {
        if (!player.canEditEntities()) return
        val source = player.level().worldObject(entityId) ?: return
        val copies = HashMap<WorldObjectEntity, WorldObjectEntity>()
        source.subtree().forEach { node ->
            val parent = if (node === source) null else node.parent?.let(copies::get) ?: return@forEach
            duplicate(node, parent)?.let { copies[node] = it }
        }
        val copy = copies[source] ?: return
        WorldObjectSpawnedPacket(copy.id).send(player as? ServerPlayer ?: return)
    }

    /** A copy of [source] with its components and scripts, put under [parent], the copy of its own parent. */
    private fun duplicate(source: WorldObjectEntity, parent: WorldObjectEntity?): WorldObjectEntity? {
        val tag = CompoundTag()
        if (!source.save(tag)) return null
        tag.remove("UUID")
        val copy = EntityType.create(tag, source.level()).orElse(null) as? WorldObjectEntity ?: return null
        parent?.let(copy::attachKeepingLocalPose)
        return copy.takeIf { source.level().addFreshEntity(it) }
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
        val loaded = server.allLevels.firstNotNullOfOrNull { it.getEntity(uuid) as? WorldObjectEntity }
        val (level, target) = if (loaded != null) {
            loaded.level() as ServerLevel to loaded.position()
        } else {
            val favorite = WorldObjectFavorites.of(server)[uuid] ?: return
            val dimension = ResourceLocation.tryParse(favorite.dimension) ?: return
            val level = server.getLevel(ResourceKey.create(Registries.DIMENSION, dimension)) ?: return
            level to Vec3(favorite.x, favorite.y, favorite.z)
        }

        val heading =
            traveler.lookAngle.multiply(1.0, 0.0, 1.0).takeIf { it.lengthSqr() > 1.0e-4 }?.normalize() ?: Vec3(
                0.0,
                0.0,
                1.0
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
        val target = server.allLevels.firstNotNullOfOrNull { it.getEntity(uuid) as? WorldObjectEntity } ?: return
        WorldObjectFavorites.add(target)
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
