package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import kotlinx.serialization.Serializable
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import ru.hollowhorizon.hollowengine.common.entities.NpcEntity
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.network.HollowAddonPacket
import ru.hollowhorizon.hollowengine.common.network.HollowPacketHandler
import ru.hollowhorizon.hollowengine.common.network.sendTrackingEntity
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.extensionOrNull
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import java.util.UUID

/** Send once at a cut, also to nearby observers. Ordinary motion stays on vanilla tracking. */
internal fun sendPlacementCut(scene: Scene) {
    val entity = scene.extensionOrNull<Entity>() ?: return
    if (entity !is NpcEntity && entity !is WorldObjectEntity) return
    val pose = CutsceneBasis(entity.x, entity.y, entity.z, scene.context.worldSpace().rotation)
    CutscenePlacementCut(entity.id, entity.uuid, pose, (entity as? NpcEntity)?.sceneTurn).sendTrackingEntity(entity)
}

@Serializable
@HollowPacketHandler(HollowPacketHandler.Direction.TO_CLIENT)
internal class CutscenePlacementCut(
    val entityId: Int,
    @Serializable(with = ForUuid::class) val uuid: UUID,
    val pose: CutsceneBasis,
    val turn: Float?,
) : HollowAddonPacket {
    override fun handle(player: Player) {
        val level = player.level()
        if (!level.isClientSide) return
        val body = level.getEntity(entityId)?.takeIf { it.uuid == uuid } ?: return
        // Leave the relative packet base alone. The server tracker still owns that delta stream.
        when (body) {
            is WorldObjectEntity -> body.applyPlacementCut(pose.x, pose.y, pose.z, pose.rotation)
            is NpcEntity -> body.applyPlacementCut(pose.x, pose.y, pose.z, turn)
        }
    }
}
