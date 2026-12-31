package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.Serializable
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.server.packs.resources.ResourceManagerReloadListener
import net.minecraft.world.entity.player.Player
import ru.hollowhorizon.hollowengine.api.ReloadListener
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.entity.player.PlayerEvent
import ru.hollowhorizon.hollowengine.common.network.HollowPacket
import ru.hollowhorizon.hollowengine.common.network.HollowPacketHandler
import ru.hollowhorizon.hollowengine.common.utils.Side
import ru.hollowhorizon.hollowengine.common.utils.currentServerOrNull

@ReloadListener(Side.SERVER)
object ServerPrefabsReloadListener : ResourceManagerReloadListener {
    override fun onResourceManagerReload(manager: ResourceManager) {
        ScenePrefabs.invalidate(LogicalSide.SERVER)
        ScenePrefabs.notifyCatalogChanged()
        Scene.reloadAll(LogicalSide.SERVER)
        SceneBindingsLifecycle.markResourcesLoaded(LogicalSide.SERVER)
        SceneBindingCleanup.cleanupAll(LogicalSide.SERVER)
        currentServerOrNull()?.let(::syncPrefabCatalogToAll)
    }
}

@HollowPacketHandler(HollowPacketHandler.Direction.TO_CLIENT)
@Serializable
class SyncPrefabCatalogPacket(val ids: List<String>) : HollowPacket {
    override fun handle(player: Player) {
        ScenePrefabs.updateSyncedCatalog(ids.mapNotNull(ResourceLocation::tryParse))
    }
}

internal fun syncPrefabCatalogTo(player: ServerPlayer) {
    val ids = ScenePrefabs.list(side = LogicalSide.SERVER).map(ResourceLocation::toString)
    SyncPrefabCatalogPacket(ids).send(player)
}

internal fun syncPrefabCatalogToAll(server: MinecraftServer) {
    val players = server.playerList?.players ?: return
    if (players.isEmpty()) return
    val ids = ScenePrefabs.list(side = LogicalSide.SERVER).map(ResourceLocation::toString)
    SyncPrefabCatalogPacket(ids).send(players)
}

@SubscribeEvent
fun onPlayerJoinSyncPrefabCatalog(event: PlayerEvent.Join) {
    val player = event.player as? ServerPlayer ?: return
    syncPrefabCatalogTo(player)
}
