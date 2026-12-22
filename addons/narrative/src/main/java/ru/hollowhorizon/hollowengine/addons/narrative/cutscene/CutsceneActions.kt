package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import kotlinx.serialization.Serializable
import net.minecraft.core.BlockPos
import net.minecraft.resources.ResourceKey
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.entities.objects.registry.WorldObjectRecord
import ru.hollowhorizon.hollowengine.common.entities.objects.registry.WorldObjectRef
import ru.hollowhorizon.hollowengine.common.entities.objects.registry.worldObjectsOrNull
import ru.hollowhorizon.hollowengine.common.network.HollowAddonPacket
import ru.hollowhorizon.hollowengine.common.network.HollowPacketHandler
import ru.hollowhorizon.hollowengine.common.utils.isPhysicalClient
import ru.hollowhorizon.hollowengine.common.utils.mcTranslate
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import java.util.UUID

fun Player.playCutscene(
    path: String, loop: Boolean = false, shared: Boolean = false, stopWhenEmpty: Boolean = loop,
): CutsceneHandle = sendCutscene(path, loop, CutsceneAnchor.WHERE_RECORDED, shared, stopWhenEmpty)

/**
 * Plays cutscene around the block's position. The [yaw] parameter rotates the entire scene.
 */
fun Player.playCutsceneAt(
    path: String,
    pos: BlockPos,
    yaw: Float = 0f,
    loop: Boolean = false,
    rotate: Boolean = true,
): CutsceneHandle {
    return playCutsceneAt(path, Vec3(pos.x + 0.5, pos.y.toDouble(), pos.z + 0.5), yaw, loop, rotate)
}

fun Player.playCutsceneAt(
    path: String,
    pos: Vec3,
    yaw: Float = 0f,
    loop: Boolean = false,
    rotate: Boolean = true,
): CutsceneHandle {
    return sendCutscene(
        path, loop,
        CutsceneAnchor(
            kind = CutsceneAnchorKind.BLOCK,
            x = pos.x.toFloat(),
            y = pos.y.toFloat(),
            z = pos.z.toFloat(),
            yaw = yaw,
            rotate = rotate,
        ),
    )
}

/**
 * Plays the cutscene around [target] (NPC, mob, vehicle, etc.)
 */
fun Player.playCutsceneNear(
    path: String,
    target: Entity,
    loop: Boolean = false,
    follow: Boolean = true,
    rotate: Boolean = true,
): CutsceneHandle {
    return sendCutscene(
        path, loop,
        CutsceneAnchor(
            kind = CutsceneAnchorKind.ENTITY,
            x = target.x.toFloat(),
            y = target.y.toFloat(),
            z = target.z.toFloat(),
            yaw = target.yRot,
            entityId = target.id,
            entityUuid = target.uuid.toString(),
            hasFallbackPosition = true,
            follow = follow,
            rotate = rotate,
        ),
    )
}

/**
 * Plays the cutscene anchored to a world object handle, using its live entity when loaded or falling back to its
 * indexed [WorldObjectRecord] position without forcing chunk loads. Returns `false` if unknown or in another dimension.
 */
fun Player.playCutsceneNear(
    path: String,
    target: WorldObjectRef,
    loop: Boolean = false,
    follow: Boolean = true,
    rotate: Boolean = true,
): Boolean = playCutsceneNear(path, target.uuid, loop, follow, rotate)

/**
 * Plays the cutscene anchored to [targetUuid], using the live entity in the player's level when loaded or falling
 * back to indexed [WorldObjectRecord] metadata without forcing chunk loads. Returns `false` if unknown or in another dimension.
 */
fun Player.playCutsceneNear(
    path: String,
    targetUuid: UUID,
    loop: Boolean = false,
    follow: Boolean = true,
    rotate: Boolean = true,
): Boolean {
    val serverPlayer = this as? ServerPlayer ?: return false
    val level = serverPlayer.serverLevel()
    val objects = serverPlayer.server.worldObjectsOrNull
    val liveEntity = objects?.loadedEntity(targetUuid)?.takeIf { it.level() === level }
        ?: level.getEntity(targetUuid)?.takeIf { !it.isRemoved }
    val record = if (liveEntity == null) objects?.record(targetUuid) else null
    val anchor = resolveCutsceneEntityAnchor(
        targetUuid = targetUuid,
        playerDimension = level.dimension(),
        loadedEntityId = liveEntity?.id,
        loadedPosition = liveEntity?.position(),
        loadedYaw = liveEntity?.yRot,
        indexedRecord = record,
        follow = follow,
        rotate = rotate,
    ) ?: return false
    sendCutscene(path, loop, anchor)
    return true
}

internal fun resolveCutsceneEntityAnchor(
    targetUuid: UUID,
    playerDimension: ResourceKey<Level>,
    loadedEntityId: Int?,
    loadedPosition: Vec3?,
    loadedYaw: Float?,
    indexedRecord: WorldObjectRecord?,
    follow: Boolean = true,
    rotate: Boolean = true,
): CutsceneAnchor? {
    if (loadedEntityId != null && loadedPosition != null) {
        return CutsceneAnchor(
            kind = CutsceneAnchorKind.ENTITY,
            x = loadedPosition.x.toFloat(),
            y = loadedPosition.y.toFloat(),
            z = loadedPosition.z.toFloat(),
            yaw = loadedYaw ?: 0f,
            entityId = loadedEntityId,
            entityUuid = targetUuid.toString(),
            hasFallbackPosition = true,
            follow = follow,
            rotate = rotate,
        )
    }
    val record = indexedRecord?.takeIf { it.dimension == playerDimension } ?: return null
    return CutsceneAnchor(
        kind = CutsceneAnchorKind.ENTITY,
        x = record.position.x.toFloat(),
        y = record.position.y.toFloat(),
        z = record.position.z.toFloat(),
        yaw = 0f,
        entityId = -1,
        entityUuid = targetUuid.toString(),
        hasFallbackPosition = true,
        follow = follow,
        rotate = rotate,
    )
}

fun Player.playCutsceneHere(
    path: String,
    loop: Boolean = false,
    follow: Boolean = false,
    rotate: Boolean = true,
): CutsceneHandle {
    return sendCutscene(
        path, loop,
        CutsceneAnchor(kind = CutsceneAnchorKind.PLAYER, follow = follow, rotate = rotate),
    )
}

/** Apply the final authored pose and release the presentation. */
fun Player.skipCutscene() {
    val player = this as? ServerPlayer ?: return
    player.serverLevel().server.execute { CutsceneStreams.endShow(player, skip = true) }
}

/** Cancel at the last accepted placement. */
fun Player.stopCutscene() {
    val player = this as? ServerPlayer ?: return
    player.serverLevel().server.execute { CutsceneStreams.endShow(player, skip = false) }
}

private fun Player.sendCutscene(
    path: String, loop: Boolean, anchor: CutsceneAnchor, shared: Boolean = false, stopWhenEmpty: Boolean = loop,
): CutsceneHandle {
    require(this is ServerPlayer) { "Cutscene playback requires a server player" }
    return CutsceneStreams.start(serverLevel(), path, listOf(this), loop, anchor, shared, stopWhenEmpty)
}

@HollowPacketHandler(HollowPacketHandler.Direction.TO_CLIENT)
@Serializable
class PlayCutscenePacket(
    val path: String,
    val loop: Boolean = false,
    val anchor: CutsceneAnchor = CutsceneAnchor.WHERE_RECORDED,
    val stream: CutsceneStream,
) : HollowAddonPacket {
    override fun handle(player: Player) {
        if (!isPhysicalClient || !player.level().isClientSide) return
        try {
            CutscenePlayer.play(path, loop, anchor, stream)
        } catch (failure: Exception) {
            player.displayClientMessage("hollowengine.commands.cutscene.mismatch".mcTranslate(path), false)
            CutsceneProgressPacket(stream.id, null, result = CutsceneResult.FAILED).send()
            HollowEngine.LOGGER.error("Could not start cutscene {}", path, failure)
        }
    }
}

@HollowPacketHandler(HollowPacketHandler.Direction.TO_CLIENT)
@Serializable
internal class StopCutscenePacket(
    @Serializable(with = ForUuid::class) val id: UUID,
    val reason: CutsceneResult,
) : HollowAddonPacket {
    override fun handle(player: Player) {
        if (isPhysicalClient && player.level().isClientSide) CutscenePlayer.stop(id, reason)
    }
}
