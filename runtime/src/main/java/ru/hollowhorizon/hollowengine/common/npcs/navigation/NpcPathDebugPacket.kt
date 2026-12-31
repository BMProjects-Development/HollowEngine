package ru.hollowhorizon.hollowengine.common.npcs.navigation

import kotlinx.serialization.Serializable
import net.minecraft.world.entity.Mob
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.pathfinder.Path
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.client.render.NpcPathDebugRenderer
import ru.hollowhorizon.hollowengine.common.network.HollowPacket
import ru.hollowhorizon.hollowengine.common.network.HollowPacketHandler
import ru.hollowhorizon.hollowengine.common.network.sendTrackingEntity
import ru.hollowhorizon.hollowengine.common.utils.isProduction

@Serializable
data class NpcPathDebugNode(
    val x: Int,
    val y: Int,
    val z: Int,
    val type: String,
    val costMalus: Float,
    val jump: Boolean = false,
    val flown: Boolean = false,
)

@Serializable
data class NpcPathDebugPoint(
    val x: Double,
    val y: Double,
    val z: Double,
)

@HollowPacketHandler(HollowPacketHandler.Direction.TO_CLIENT)
@Serializable
data class NpcPathDebugPacket(
    val entityId: Int,
    val nodes: List<NpcPathDebugNode>,
    val nextNodeIndex: Int,
    val targetX: Int,
    val targetY: Int,
    val targetZ: Int,
    val reached: Boolean,
    val steeringTarget: NpcPathDebugPoint,
    val lookTarget: NpcPathDebugPoint? = null,
    val speedShare: Float = 1f,
) : HollowPacket {
    override fun handle(player: Player) {
        NpcPathDebugRenderer.update(this)
    }
}

private const val DEBUG_SYNC_INTERVAL = 10

internal fun sendDebugPath(
    mob: Mob, currentPath: Path, share: Double, steeringTarget: Vec3?, lookTarget: Vec3?,
) {
    if (isProduction || mob.level().isClientSide || mob.tickCount % DEBUG_SYNC_INTERVAL != 0) return
    if (steeringTarget == null) return
    val target = currentPath.target
    val npcPath = currentPath as? NpcPath
    NpcPathDebugPacket(
        mob.id,
        List(currentPath.nodeCount) { index ->
            val node = currentPath.getNode(index)
            NpcPathDebugNode(
                node.x, node.y, node.z, node.type.name, node.costMalus,
                jump = npcPath?.isJumpTo(index) == true,
                flown = npcPath?.isFlownTo(index) == true,
            )
        },
        currentPath.nextNodeIndex,
        target.x,
        target.y,
        target.z,
        currentPath.canReach(),
        NpcPathDebugPoint(steeringTarget.x, steeringTarget.y, steeringTarget.z),
        lookTarget?.let { NpcPathDebugPoint(it.x, it.y, it.z) },
        share.toFloat(),
    ).sendTrackingEntity(mob)
}
