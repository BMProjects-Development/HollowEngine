package ru.hollowhorizon.hollowengine.common.entities.objects.registry

import net.minecraft.server.level.ServerLevel
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.entity.EntityEvent
import ru.hollowhorizon.hollowengine.common.events.entity.EntityLoadedEvent
import ru.hollowhorizon.hollowengine.common.events.level.LevelEvent

@SubscribeEvent
fun onWorldObjectJoinedLevel(event: EntityLoadedEvent) {
    val entity = event.entity as? WorldObjectEntity ?: return
    if (entity.level().isClientSide) return
    entity.server?.worldObjectsOrNull?.onJoined(entity)
}

@SubscribeEvent
fun onWorldObjectRemoved(event: EntityEvent.Removed) {
    val entity = event.entity as? WorldObjectEntity ?: return
    if (entity.level().isClientSide) return
    entity.server?.worldObjectsOrNull?.onRemoved(entity, event.reason)
}

@SubscribeEvent
fun onWorldObjectChunkLoaded(event: LevelEvent.ChunkEntitiesLoaded) {
    event.serverLevel.server.worldObjectsOrNull?.onChunkEntitiesLoaded(event.serverLevel, event.chunk.toLong())
}

@SubscribeEvent
fun onWorldObjectLevelSaved(event: LevelEvent.Save) {
    val level = event.level as? ServerLevel ?: return
    level.server.worldObjectsOrNull?.onLevelSaved(level, skipSave = event.skipSave)
}

@SubscribeEvent
fun onWorldObjectLevelUnload(event: LevelEvent.Unload) {
    val level = event.level as? ServerLevel ?: return
    level.server.worldObjectsOrNull?.onLevelUnload(level)
}
