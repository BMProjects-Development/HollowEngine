package ru.hollowhorizon.hollowengine.common.colliders

import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.binding.modelNodes
import ru.hollowhorizon.hollowengine.common.colliders.ServerColliderPoses.HISTORY_TICKS
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjects
import ru.hollowhorizon.hollowengine.common.events.level.LevelEvent
import ru.hollowhorizon.hollowengine.common.events.tick.TickEvent
import ru.hollowhorizon.hollowengine.common.models.ModelRig

/**
 * Where the colliders of every entity are on the server, tick by tick.
 *
 * The server runs the animator the client draws with, so an animated limb is where players saw it, and
 * keeps the last [HISTORY_TICKS] ticks: a client sees the world late by its ping, and what it claims to
 * have hit is checked against the ticks it could have been looking at.
 */
object ServerColliderPoses {
    const val HISTORY_TICKS = 10

    private val rigs = EntityRigs { model -> ServerColliderAssets.of(model).rig }

    private val tracks = ColliderPoseTracks(
        HISTORY_TICKS,
        assetsOf = { model -> ServerColliderAssets.of(model).pose },
        rigOf = { entity, node -> rigs.of(entity, node) },
        posedAnyway = { model -> ServerColliderAssets.of(model).runsOnServer },
    )

    /** The entities of each level with colliders, and those whose colliders act on bodies, as of the last tick. */
    private val hosts = HashMap<Level, List<ColliderHost>>()
    private val physical = HashMap<Level, List<PosedHost>>()

    /** The colliders of [entity] as of the last tick, placed now if it has none yet. */
    fun current(entity: Entity): List<EntityCollider> = recent(entity).firstOrNull().orEmpty()

    /** The colliders of [entity] over the last ticks, newest first. */
    fun recent(entity: Entity): List<List<EntityCollider>> =
        if (entity.level().isClientSide) emptyList() else tracks.track(entity)?.history.orEmpty()

    /** All collider specs across [entity]'s models and standalone scene objects. */
    fun specs(entity: Entity): List<Pair<String?, ColliderAttachmentSpec>> = rigs.allSpecs(entity)

    /** The rig of [entity]'s first model with what it hangs on it, the colliders of nested models gathered in. */
    fun rig(entity: Entity): ModelRig? {
        val node = entity.modelNodes().firstOrNull() ?: return null
        return rigs.of(entity, node)
    }

    internal fun hostsIn(level: Level): List<ColliderHost> = hosts[level].orEmpty()

    internal fun physicalIn(level: Level): List<PosedHost> = physical[level].orEmpty()

    /** Lets go of [level], which is closing: what is kept here holds its entities, and they hold it. */
    internal fun forget(level: Level) {
        hosts.remove(level)
        physical.remove(level)
        ColliderTouches.forget(level)
        ColliderPathObstacles.forget(level)
    }

    internal fun tick(level: Level, entities: List<Entity>) {
        val posed = entities.mapNotNull { entity -> tracks.track(entity, advance = true)?.let { entity to it } }
        hosts[level] = posed.mapNotNull { (entity, track) -> track.bounds?.let { ColliderHost(entity, it) } }
        physical[level] = posed.mapNotNull { (entity, track) -> PosedHost.of(entity, track.history) }
        ColliderTouches.post(level, posed.map { (entity, track) -> entity to track.history })
    }
}

@SubscribeEvent
fun onColliderServerTick(event: TickEvent.Server) {
    event.server.allLevels.forEach { level ->
        val entities = (AttachmentRegistry.entitySnapshots(level).map { it.first } + WorldObjects.all(level)).distinct()
        ServerColliderPoses.tick(level, entities)
        ColliderPathObstacles.update(level, entities)
    }
}

@SubscribeEvent
fun onColliderLevelUnload(event: LevelEvent.Unload) {
    EntityColliders.forget(event.level)
    if (!event.level.isClientSide) ServerColliderPoses.forget(event.level)
}
