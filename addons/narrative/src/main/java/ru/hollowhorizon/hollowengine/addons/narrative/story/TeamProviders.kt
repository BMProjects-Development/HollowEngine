@file:kotlinx.serialization.UseSerializers(ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid::class)

package ru.hollowhorizon.hollowengine.addons.narrative.story

import dev.ftb.mods.ftbteams.api.FTBTeamsAPI
import dev.ftb.mods.ftbteams.api.Team
import dev.ftb.mods.ftbteams.api.TeamManager
import dev.ftb.mods.ftbteams.api.event.PlayerJoinedPartyTeamEvent
import dev.ftb.mods.ftbteams.api.event.PlayerLeftPartyTeamEvent
import dev.ftb.mods.ftbteams.api.event.TeamEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.job
import kotlinx.serialization.Serializable
import net.minecraft.server.MinecraftServer
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.utils.ModList
import xaero.pac.common.server.api.OpenPACServerAPI
import xaero.pac.common.server.config.ServerConfig
import xaero.pac.common.server.parties.party.api.IPartyManagerAPI
import xaero.pac.common.server.parties.party.api.IServerPartyAPI
import java.util.UUID
import java.util.function.Consumer
import java.util.stream.Collectors

/** Team UUIDs belong to their provider's namespace. */
@Serializable
data class StoryTeamId(val provider: String, val id: UUID)

@Serializable
data class StoryTeam(val id: StoryTeamId, val members: Set<UUID>)

/** Only a ready provider can confirm that a party is gone. */
sealed interface TeamLookup {
    data object Unavailable : TeamLookup
    data object Missing : TeamLookup
    data class Found(val team: StoryTeam) : TeamLookup
}

/**
 * A party source queried on the server thread. Membership snapshots include offline players.
 * Return Unavailable until the source can answer authoritatively. Missing means a confirmed absence.
 */
interface TeamProvider {
    val id: String
    fun byId(server: MinecraftServer, id: UUID): TeamLookup
    fun byMember(server: MinecraftServer, member: UUID): TeamLookup
}

object TeamProviders {
    val ftbTeams: TeamProvider = OptionalTeamProvider("ftbteams") { FtbTeams }
    val openParties: TeamProvider = OptionalTeamProvider("openpartiesandclaims") { OpenParties }

    private val providers = linkedMapOf(ftbTeams.id to ftbTeams, openParties.id to openParties)

    /** Registers an addon provider while its scope is active. An ID is never silently reassigned. */
    fun register(provider: TeamProvider, scope: CoroutineScope) {
        val id = provider.id
        val job = scope.coroutineContext.job
        require(id.isNotBlank()) { "A team provider ID must be non-blank" }
        require(job.isActive) { "Cannot register team provider '$id' in an inactive scope" }
        synchronized(providers) {
            require(id !in providers) { "Team provider '$id' is already registered" }
            providers[id] = provider
        }
        job.invokeOnCompletion {
            synchronized(providers) {
                if (providers[id] === provider) providers.remove(id)
            }
        }
    }

    internal fun find(id: String): TeamProvider? = synchronized(providers) { providers[id] }

    internal fun byId(server: MinecraftServer, id: StoryTeamId): TeamLookup =
        when (val result = find(id.provider)?.byId(server, id.id) ?: TeamLookup.Unavailable) {
            is TeamLookup.Found -> if (result.team.id == id) result else TeamLookup.Unavailable
            else -> result
        }

    internal fun byMember(server: MinecraftServer, provider: TeamProvider, member: UUID): TeamLookup {
        if (find(provider.id) !== provider) return TeamLookup.Unavailable
        return when (val result = provider.byMember(server, member)) {
            is TeamLookup.Found ->
                if (result.team.id.provider == provider.id && member in result.team.members) result else TeamLookup.Unavailable
            else -> result
        }
    }

    internal fun listenFtb(): AutoCloseable =
        if (ModList.isLoaded("ftbteams")) try {
            FtbTeams.listen()
        } catch (failure: LinkageError) {
            HollowEngine.LOGGER.warn("Cannot subscribe to FTB Teams events; membership snapshots remain active", failure)
            AutoCloseable {}
        } else AutoCloseable {}
}

/** The public provider can be referenced without loading classes of the optional mod. */
private class OptionalTeamProvider(override val id: String, load: () -> TeamProvider) : TeamProvider {
    private val delegate by lazy { if (ModList.isLoaded(id)) load() else null }

    override fun byId(server: MinecraftServer, id: UUID) = delegate?.byId(server, id) ?: TeamLookup.Unavailable
    override fun byMember(server: MinecraftServer, member: UUID) = delegate?.byMember(server, member) ?: TeamLookup.Unavailable
}

private abstract class InstalledTeamProvider(final override val id: String) : TeamProvider {
    private var reported = false

    protected inline fun read(server: MinecraftServer, query: () -> TeamLookup): TeamLookup {
        if (server.tickCount == 0) return TeamLookup.Unavailable
        return try {
            query()
        } catch (failure: RuntimeException) {
            unavailable(failure)
        } catch (failure: LinkageError) {
            unavailable(failure)
        }
    }

    protected fun unavailable(failure: Throwable): TeamLookup {
        if (!reported) HollowEngine.LOGGER.warn("Story team provider '{}' is unavailable", id, failure)
        reported = true
        return TeamLookup.Unavailable
    }

    protected fun found(uuid: UUID, members: Set<UUID>) = TeamLookup.Found(StoryTeam(StoryTeamId(id, uuid), members))
}

private object FtbTeams : InstalledTeamProvider("ftbteams") {
    private fun manager(): TeamManager? = FTBTeamsAPI.api()?.takeIf { it.isManagerLoaded }?.manager

    override fun byId(server: MinecraftServer, id: UUID) = lookup(server) { it.getTeamByID(id).orElse(null) }
    override fun byMember(server: MinecraftServer, member: UUID) = lookup(server) { it.getTeamForPlayerID(member).orElse(null) }

    private inline fun lookup(server: MinecraftServer, select: (TeamManager) -> Team?): TeamLookup = read(server) {
        val manager = manager()?.takeIf { it.server === server } ?: return@read TeamLookup.Unavailable
        val team = select(manager)?.takeIf { it.isPartyTeam } ?: return@read TeamLookup.Missing
        found(team.id, team.members.toSet())
    }

    fun listen(): AutoCloseable {
        val join = Consumer<PlayerJoinedPartyTeamEvent> { event ->
            val player = event.player
            val server = player.server ?: return@Consumer
            val team = StoryTeamId(id, event.team.id)
            server.onStoryThread { StoryOwners.ftbJoined(server, player, team) }
        }
        val leave = Consumer<PlayerLeftPartyTeamEvent> { event ->
            val server = manager()?.server ?: return@Consumer
            val team = StoryTeamId(id, event.team.id)
            val member = event.playerId
            val deleted = event.teamDeleted
            server.onStoryThread { StoryOwners.ftbLeft(server, team, member, deleted) }
        }
        val joined = TeamEvent.PLAYER_JOINED_PARTY
        val left = TeamEvent.PLAYER_LEFT_PARTY
        joined.register(join)
        try {
            left.register(leave)
        } catch (failure: Throwable) {
            joined.unregister(join)
            throw failure
        }
        return AutoCloseable {
            try { left.unregister(leave) } finally { joined.unregister(join) }
        }
    }

    private fun MinecraftServer.onStoryThread(action: () -> Unit) {
        if (isSameThread) action() else execute(action)
    }
}

private object OpenParties : InstalledTeamProvider("openpartiesandclaims") {
    override fun byId(server: MinecraftServer, id: UUID) = lookup(server) { it.getPartyById(id) }
    override fun byMember(server: MinecraftServer, member: UUID) = lookup(server) { it.getPartyByMember(member) }

    private inline fun lookup(server: MinecraftServer, select: (IPartyManagerAPI) -> IServerPartyAPI?): TeamLookup = read(server) {
        lookupEnabledParties(ServerConfig.CONFIG.partiesEnabled.get()) {
            val manager = OpenPACServerAPI.get(server)?.partyManager ?: return@lookupEnabledParties TeamLookup.Unavailable
            val party = select(manager) ?: return@lookupEnabledParties TeamLookup.Missing
            found(party.id, party.memberInfoStream.use { members -> members.map { it.getUUID() }.collect(Collectors.toSet()) })
        }
    }
}

internal inline fun lookupEnabledParties(enabled: Boolean?, lookup: () -> TeamLookup): TeamLookup =
    if (enabled == true) lookup() else TeamLookup.Unavailable
