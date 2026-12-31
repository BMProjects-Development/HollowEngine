package ru.hollowhorizon.hollowengine.common.network

import kotlinx.serialization.Serializable
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ChunkTrackingView
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.Level
import ru.hollowhorizon.hollowengine.bridge.world.CameraChunkTracker
import ru.hollowhorizon.hollowengine.common.utils.PlayerPermissions
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForResourceLocation
import kotlin.math.abs

internal const val CAMERA_CHUNK_RADIUS = 8
const val MAX_CHUNK_CAMERAS = 4

@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
internal class CameraChunksPacket(
    val dimension: @Serializable(ForResourceLocation::class) ResourceLocation,
    val centers: List<Long>,
) : HollowPacket {
    override fun handle(player: Player) {
        val editor = player as? ServerPlayer ?: return
        val level = editor.serverLevel()
        if (dimension != level.dimension().location() || centers.size > MAX_CHUNK_CAMERAS) return
        editor.trackCameraChunks(CameraChunkTracker.EDITOR,
            if (editor.mayStreamCameraChunks()) centers.map(::ChunkPos) else emptyList())
    }
}

/** Server-selected camera centers only. An empty set releases just this owner. */
fun ServerPlayer.trackCameraChunks(owner: Any, centers: Collection<ChunkPos>) {
    val level = serverLevel()
    check(level.server.isSameThread)
    val radius = minOf(CAMERA_CHUNK_RADIUS, requestedViewDistance().coerceIn(2, level.server.playerList.viewDistance))
    val limit = (Level.MAX_LEVEL_SIZE shr 4) - radius - 2
    val views = centers.asSequence().distinct()
        .filter { abs(it.x.toLong()) <= limit && abs(it.z.toLong()) <= limit && level.worldBorder.isWithinBounds(it) }
        .take(MAX_CHUNK_CAMERAS)
        .map { ChunkTrackingView.Positioned(it, radius) }.toList()
    (level.chunkSource.chunkMap as CameraChunkTracker).`hollowengine$trackCameraChunks`(this, owner, views)
}

internal fun ServerPlayer.mayStreamCameraChunks(): Boolean =
    hasPermissions(PlayerPermissions.GAMEMASTER) || server.isSingleplayerOwner(gameProfile)
