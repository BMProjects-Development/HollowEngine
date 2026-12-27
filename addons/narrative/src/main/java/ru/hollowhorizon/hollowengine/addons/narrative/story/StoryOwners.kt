package ru.hollowhorizon.hollowengine.addons.narrative.story

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.job
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import net.minecraft.world.level.storage.LevelResource
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.coroutines.coroutineScope
import ru.hollowhorizon.hollowengine.common.coroutines.runtimeContext
import ru.hollowhorizon.hollowengine.common.data.DataKey
import ru.hollowhorizon.hollowengine.common.data.data
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.entity.EntityEvent
import ru.hollowhorizon.hollowengine.common.events.entity.EntityLoadedEvent
import ru.hollowhorizon.hollowengine.common.events.level.LevelEvent
import ru.hollowhorizon.hollowengine.common.events.server.ServerEvent
import ru.hollowhorizon.hollowengine.common.events.tick.TickEvent
import ru.hollowhorizon.hollowengine.common.scripting.ScriptFailedEvent
import ru.hollowhorizon.hollowengine.common.scripting.ScriptStartedEvent
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScript
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeSection
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForCompoundNBT
import java.nio.file.Path
import java.util.UUID

/**
 * The owners stories run for, and how each keeps its runs: the server in a file of the world, an entity in its
 * own data, a node in its save, a team by its provider-qualified ID in a world file.
 */
object StoryOwners {
    private val servers = HashMap<MinecraftServer, StoryRuns>()
    private val entities = HashMap<Entity, StoryRuns>()
    private val nodes = HashMap<NodeScript, StoryRuns>()

    private val ENTITY_STORIES = DataKey("hollowengine-narrative:stories", ForCompoundNBT, null)
    private val PERSONAL_TEAMS = DataKey("hollowengine-narrative:personal-teams", ForCompoundNBT, null)

    fun server(server: MinecraftServer): StoryRuns = servers.getOrPut(server) { StoryRuns(ServerOwner(server)) }

    fun entity(entity: Entity): StoryRuns {
        check(!entity.level().isClientSide) { "Stories run on the server" }
        return entities.getOrPut(entity) { StoryRuns(EntityOwner(entity)) }.also {
            if (entity is ServerPlayer) refreshPersonal(entity, it)
        }
    }

    /** Explicit provider selection: do not merge FTB Teams with Open Parties if both are installed. */
    fun team(player: ServerPlayer, provider: TeamProvider): StoryRuns? {
        val server = player.server ?: return null
        check(server.isSameThread) { "Team stories are accessed on the server thread" }
        val result = TeamProviders.byMember(server, provider, player.uuid) as? TeamLookup.Found ?: return null
        entities[player]?.let { refreshPersonal(player, it) }
        return StoryTeamOwners.acquire(server, result.team)
    }

    /** Starts a provider-qualified story in the party, or an explicitly marked personal fallback if solo. */
    internal fun launchTeamStory(
        player: ServerPlayer, provider: TeamProvider, key: String, block: @State suspend () -> Unit,
    ): StoryHandle<Unit>? {
        val server = player.server ?: return null
        check(server.isSameThread) { "Team stories are accessed on the server thread" }
        return when (val result = TeamProviders.byMember(server, provider, player.uuid)) {
            TeamLookup.Unavailable -> null
            TeamLookup.Missing -> {
                val personal = entity(player)
                updatePersonal(player, personal, provider.id, null)
                personal.launchTeamCompatible(provider.id, key, block)
            }
            is TeamLookup.Found -> {
                entities[player]?.let {
                    updatePersonal(player, it, provider.id, result.team.id.id, explicitJoin = true)
                    it.stopForTeam(provider.id)
                }
                StoryTeamOwners.acquire(server, result.team).launch(key, block)
            }
        }
    }

    fun team(server: MinecraftServer, id: StoryTeamId): StoryRuns? {
        check(server.isSameThread) { "Team stories are accessed on the server thread" }
        val result = TeamProviders.byId(server, id) as? TeamLookup.Found ?: return null
        return StoryTeamOwners.acquire(server, result.team)
    }

    /** Only loaded personal story owners and existing team story owners are reconciled. */
    @SubscribeEvent
    fun onTeamTick(event: TickEvent.Server) {
        if (event.server.tickCount % 10 != 0) return
        entities.entries.toList().forEach { (entity, runs) ->
            if (entity is ServerPlayer && entity.server === event.server && runs.personalTeamProviders.isNotEmpty()) refreshPersonal(entity, runs)
        }
        StoryTeamOwners.reconcile(event.server)
    }

    internal fun ftbJoined(server: MinecraftServer, player: ServerPlayer, team: StoryTeamId) {
        if (player.server !== server) return
        entities[player]?.let { runs ->
            if (team.provider in runs.personalTeamProviders) updatePersonal(player, runs, team.provider, team.id, explicitJoin = true)
        }
        StoryTeamOwners.reconcile(server)
    }

    internal fun ftbLeft(server: MinecraftServer, team: StoryTeamId, member: UUID, deleted: Boolean) {
        StoryTeamOwners.leave(server, team, member, deleted)
        server.playerList.getPlayer(member)?.let { player ->
            entities[player]?.let { if (team.provider in it.personalTeamProviders) updatePersonal(player, it, team.provider, null) }
        }
    }

    private fun refreshPersonal(player: ServerPlayer, runs: StoryRuns) {
        val server = player.server ?: return
        if (!server.isSameThread) return
        runs.personalTeamProviders.mapNotNull(TeamProviders::find).forEach { provider ->
            when (val membership = TeamProviders.byMember(server, provider, player.uuid)) {
                TeamLookup.Unavailable -> Unit
                TeamLookup.Missing -> updatePersonal(player, runs, provider.id, null)
                is TeamLookup.Found -> updatePersonal(player, runs, provider.id, membership.team.id.id)
            }
        }
    }

    private fun updatePersonal(player: ServerPlayer, runs: StoryRuns, provider: String, team: UUID?, explicitJoin: Boolean = false) {
        val saved = player.data[PERSONAL_TEAMS]?.copy() ?: CompoundTag()
        val previous = saved.getString(provider).takeIf { saved.contains(provider) }
        val next = team?.toString().orEmpty()
        if (previous == next) return
        if (joinedPersonalTeam(previous, next, explicitJoin)) runs.stopForTeam(provider)
        saved.putString(provider, next)
        player.data[PERSONAL_TEAMS] = saved
    }

    fun node(node: NodeScript): StoryRuns = nodes[node] ?: throw StoryException("Node '${node.path}' is not running")

    /** The runs of the node [path] the server runs on a [Scene], not attached to a scene object. */
    fun serverNode(path: String): StoryRuns? = nodes.entries.firstOrNull { (node, _) -> node.path == path && node.owner is Scene }?.value

    /** The paths of the nodes the server runs on a [Scene]. */
    val serverNodes: List<String> get() = nodes.keys.filter { it.owner is Scene }.map { it.path }

    /** Makes every script that starts reachable to stories, and gives nodes their runs and their entry stage. */
    @SubscribeEvent
    fun onScriptStarted(event: ScriptStartedEvent) {
        if ((event.script as? NodeScript)?.side == LogicalSide.CLIENT) return
        StoryInstances.register(event.script, event.scope) // Каждый скрипт может содержать State-функции, поэтому их нужно зарегистрировать
        val node = event.script as? NodeScript ?: return
        val runs = StoryRuns(NodeOwner(node, event.scope))
        nodes[node] = runs
        event.scope.coroutineContext.job.invokeOnCompletion { nodes.remove(node, runs) }
        node.section(NODE_SECTION, object : NodeSection {
            override fun save(): Tag? = runs.save().takeIf { !it.isEmpty }

            override fun load(tag: Tag) {
                (tag as? CompoundTag)?.let(runs::load)
            }
        })
        val entry = event.entry ?: return
        runCatching {
            node(node).launch(
                NODE_ENTRY_KEY, StoryInstances.keyOf(node), entry
            )
        }.onFailure { HollowEngine.LOGGER.error("Cannot start node '{}' at stage '{}'", node.path, entry, it) }
    }

    @SubscribeEvent
    fun onScriptFailed(event: ScriptFailedEvent) = StoryWaits.failed(event.id)

    @SubscribeEvent
    fun onLevelLoad(event: LevelEvent.Load) {
        val server = event.level.server ?: return
        if (event.level.dimension() != Level.OVERWORLD) return
        StoryDeferredReplays.load(StoryStore(deferredFile(server)).read() ?: CompoundTag())
        StoryStore(serverFile(server)).read()?.let(server(server)::load)
        StoryTeamOwners.load(server)
    }

    @SubscribeEvent
    fun onLevelSave(event: LevelEvent.Save) {
        val server = event.level.server ?: return
        if (event.level.dimension() == Level.OVERWORLD) saveServer(server)
    }

    @SubscribeEvent
    fun onServerStopping(event: ServerEvent.Stoping) {
        saveServer(event.server)
        servers.remove(event.server)
        StoryTeamOwners.close(event.server, writeSave = false)
        StoryWaits.clear()
        StoryDeferredReplays.clear()
    }

    @SubscribeEvent
    fun onEntityLoaded(event: EntityLoadedEvent) {
        val entity = event.entity
        if (entity.level().isClientSide) return
        if (entity is ServerPlayer) entity.server?.let(StoryTeamOwners::reconcile)
        StoryWaits.entityLoaded(entity.uuid)
        StoryDeferredReplays.entityLoaded(entity)
        entities[entity]?.let {
            if (entity is ServerPlayer) refreshPersonal(entity, it)
            it.wake()
            return
        }
        entity.data[ENTITY_STORIES]?.let { saved ->
            val runs = StoryRuns(EntityOwner(entity))
            entities[entity] = runs
            runs.loadSuspended(saved)
            if (entity is ServerPlayer) refreshPersonal(entity, runs)
            runs.wake()
        }
    }

    /** An entity keeps its runs in its own data, written as the entity is saved, so the save has them as they are. */
    @SubscribeEvent
    fun onEntitySaving(event: EntityEvent.Saving) {
        val entity = event.entity
        val runs = entities[entity] ?: return
        if (runs.keys.isEmpty()) entity.data.remove(ENTITY_STORIES) else entity.data[ENTITY_STORIES] = runs.save()
    }

    /**
     * A player is the same object after a dimension change and keeps its runs; any other entity leaving its level
     * takes them along. Only a destroyed entity ends its stories, and never a player, which is removed when it
     * respawns as well.
     */
    @SubscribeEvent
    fun onEntityRemoved(event: EntityEvent.Removed) {
        val entity = event.entity
        if (entity is Player && event.reason == Entity.RemovalReason.CHANGED_DIMENSION) return
        val runs = entities.remove(entity) ?: return
        if (event.reason.shouldDestroy() && entity !is Player) runs.keys.toList().forEach(runs::stop)
    }

    private fun saveServer(server: MinecraftServer) {
        StoryTeamOwners.save(server)
        if (StoryDeferredReplays.changed) StoryStore(deferredFile(server)).write(StoryDeferredReplays.save())
        val runs = servers[server] ?: return
        StoryStore(serverFile(server)).write(runs.save())
    }

    private fun deferredFile(server: MinecraftServer): Path =
        server.getWorldPath(LevelResource.ROOT).resolve("data").resolve("hollowengine-narrative-deferred.dat")

    private fun serverFile(server: MinecraftServer): Path =
        server.getWorldPath(LevelResource.ROOT).resolve("data").resolve("hollowengine-narrative-stories.dat")

    private class ServerOwner(override val server: MinecraftServer) : StoryOwner {
        override val scope: CoroutineScope get() = server.runtimeContext.scope
        override val entity: Entity? get() = null
    }

    private class EntityOwner(override val entity: Entity) : StoryOwner {
        override val scope: CoroutineScope get() = entity.coroutineScope
        override val server: MinecraftServer
            get() = entity.server ?: throw StoryException("Entity ${entity.uuid} has no server")
    }

    private class NodeOwner(private val node: NodeScript, override val scope: CoroutineScope) : StoryOwner {
        override val server: MinecraftServer get() = node.server
        override val entity: Entity? get() = node.entity
        override val description: String get() = "Node ${node.path}"
    }

    private const val NODE_SECTION = "hollowengine-narrative:stories"

    /** The run a node started with an entry stage, by `/hollowengine scripting run` or the editor, is kept under. */
    const val NODE_ENTRY_KEY = "main"
}
