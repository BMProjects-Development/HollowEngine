package ru.hollowhorizon.hollowengine.addons.narrative.story

import kotlinx.coroutines.CoroutineScope
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.StringTag
import net.minecraft.nbt.Tag
import net.minecraft.server.MinecraftServer
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.storage.LevelResource
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.coroutines.runtimeContext
import java.util.UUID
import java.nio.file.Files
import java.nio.file.Path

/** Tracks only parties whose story owner was requested or restored, including all their offline member UUIDs. */
internal object StoryTeamOwners {
    private val servers = HashMap<MinecraftServer, MutableMap<StoryTeamId, TeamOwner>>()
    private val unreadable = HashSet<MinecraftServer>()

    private fun owners(server: MinecraftServer): MutableMap<StoryTeamId, TeamOwner> {
        load(server)
        return servers.getValue(server)
    }


    fun acquire(server: MinecraftServer, team: StoryTeam): StoryRuns {
        val owners = owners(server)
        if (server in unreadable) throw StoryException("Cannot start team stories: the saved team book is unreadable")
        val owner = owners.getOrPut(team.id) { TeamOwner(server, team.id, emptySet()) }
        update(owner, TeamLookup.Found(team))
        return owner.runs
    }

    /** Saved membership is evidence for an offline departure, not proof the provider is available now. */
    fun load(server: MinecraftServer) {
        if (server in servers) return
        val owners = LinkedHashMap<StoryTeamId, TeamOwner>()
        servers[server] = owners
        val tag = store(server).read()
        if (tag == null) {
            if (hasSave(file(server))) failedLoad(server, owners)
            return
        }
        try {
            decodeTeamBook(tag).forEach { saved ->
                val owner = TeamOwner(server, saved.id, saved.members)
                owner.runs.loadSuspended(saved.runs)
                owners[saved.id] = owner
            }
        } catch (failure: Exception) {
            failedLoad(server, owners, failure)
        }
    }

    private fun failedLoad(server: MinecraftServer, owners: MutableMap<StoryTeamId, TeamOwner>, failure: Exception? = null) {
        unreadable += server
        owners.clear()
        HollowEngine.LOGGER.error("Cannot load saved team stories; leaving {} untouched", file(server), failure)
    }

    fun save(server: MinecraftServer) {
        val owners = servers[server] ?: return
        if (server in unreadable) return
        val active = owners.values.filter { it.runs.keys.isNotEmpty() }
        val path = file(server)
        if (active.isEmpty() && !hasSave(path)) return
        store(server).write(CompoundTag().apply {
            put("teams", ListTag().apply {
                active.forEach { owner ->
                    add(CompoundTag().apply {
                        putString("provider", owner.team.provider)
                        putUUID("id", owner.team.id)
                        put("members", ListTag().apply { owner.membership.known.forEach { add(StringTag.valueOf(it.toString())) } })
                        put("runs", owner.runs.save())
                    })
                }
            })
        })
    }

    fun close(server: MinecraftServer, writeSave: Boolean = true) {
        if (writeSave) save(server)
        unreadable.remove(server)
        servers.remove(server)?.values?.forEach { owner ->
            owner.membership.unavailable()
            owner.runs.sleepAll("team provider suspended")
        }
    }

    fun reconcile(server: MinecraftServer) {
        val owners = owners(server)
        if (server in unreadable) return
        owners.values.toList().forEach { owner ->
            val current = TeamProviders.byId(server, owner.team)
            if (current == TeamLookup.Missing) delete(server, owner.team) else update(owner, current)
        }
    }

    private fun update(owner: TeamOwner, lookup: TeamLookup) {
        when (lookup) {
            TeamLookup.Missing -> error("Deleted teams must be removed before updating")
            TeamLookup.Unavailable -> {
                if (owner.membership.unavailable()) owner.runs.sleepAll("team provider unavailable")
            }
            is TeamLookup.Found -> {
                val wasAvailable = owner.membership.available
                val removed = owner.membership.confirm(lookup.team.members)
                removed.forEach(owner.runs::cancelMember)
                if (!wasAvailable) owner.runs.wake()
            }
        }
    }

    fun leave(server: MinecraftServer, team: StoryTeamId, member: UUID, deleted: Boolean) {
        if (deleted) {
            delete(server, team)
        } else {
            val owner = servers[server]?.get(team) ?: return
            owner.membership.leave(member)
            owner.runs.cancelMember(member)
        }
    }

    private fun delete(server: MinecraftServer, team: StoryTeamId) {
        val owner = servers[server]?.remove(team) ?: return
        owner.membership.unavailable()
        owner.runs.stopTeam()
    }

    private fun file(server: MinecraftServer): Path =
        server.getWorldPath(LevelResource.ROOT).resolve("data/hollowengine-narrative-teams.dat")

    private fun hasSave(path: Path): Boolean = Files.exists(path) || Files.exists(path.resolveSibling("${path.fileName}_old"))

    private fun store(server: MinecraftServer) = StoryStore(file(server))

    private class TeamOwner(
        override val server: MinecraftServer,
        override val team: StoryTeamId,
        known: Set<UUID>,
    ) : StoryOwner {
        val membership = TeamMembership(known)
        val runs = StoryRuns(this)

        override val scope: CoroutineScope get() = server.runtimeContext.scope
        override val entity: Entity? get() = null
        override val available: Boolean get() = membership.available
        override val members: Set<UUID> get() = membership.known
        override val description: String get() = "Team ${team.provider}:${team.id}"
    }
}

/** Contains the last authoritative snapshot, not an online player list. */
internal class TeamMembership(initial: Set<UUID>) {
    var known: Set<UUID> = initial.toSet()
        private set
    var available = false
        private set

    fun confirm(next: Set<UUID>): Set<UUID> {
        val removed = known - next
        known = next.toSet()
        available = true
        return removed
    }

    fun unavailable(): Boolean = available.also { available = false }

    fun leave(member: UUID) {
        known = known - member
    }
}

/** Legacy saves (null observation) do not establish that a join happened. Empty means previously no party. */
internal fun joinedPersonalTeam(previous: String?, next: String, explicit: Boolean): Boolean =
    next.isNotEmpty() && previous != next && (explicit || previous != null)

internal data class SavedTeamStory(val id: StoryTeamId, val members: Set<UUID>, val runs: CompoundTag)

/** Validate the whole book before accepting an empty/partial result. */
internal fun decodeTeamBook(tag: CompoundTag): List<SavedTeamStory> {
    val teams = tag.get("teams") as? ListTag ?: throw StoryException("Missing team stories list")
    return teams.map { entry ->
        val team = entry as? CompoundTag ?: throw StoryException("Invalid team record")
        require(team.hasUUID("id") && team.contains("provider", Tag.TAG_STRING.toInt())) { "Missing team identity" }
        val provider = team.getString("provider")
        require(provider.isNotBlank()) { "Empty team provider" }
        val members = team.get("members") as? ListTag ?: throw StoryException("Missing team membership")
        val runs = team.get("runs") as? CompoundTag ?: throw StoryException("Missing team runs")
        SavedTeamStory(StoryTeamId(provider, team.getUUID("id")), members.map { UUID.fromString(it.asString) }.toSet(), runs)
    }.also { decoded ->
        require(decoded.map { it.id }.distinct().size == decoded.size) { "Duplicate saved team owners" }
    }
}

/** Stops only the outermost branches belonging to a departing member; unrelated branches stay alive. */
internal fun StoryRun.cancelMember(member: UUID) {
    children.values.toList().forEach { child ->
        if (child.branchMember == member) {
            child.stopTeamTree()
        } else child.cancelMember(member)
    }
}

/** Ends a personal run when its player joins a team, undoing the reversible effects of its active stages. */
internal fun StoryRun.stopForTeam() {
    tree().forEach { it.transitions.cancel() }
    journal.undoActiveStages(activeJournalStages())
    stopTeamTree()
}

/** Sleeping descendants have no active parent Job to cancel them; stop every saved branch explicitly. */
internal fun StoryRun.stopTeamTree() {
    tree().toList().asReversed().forEach { run ->
        StoryWaits.forget(run)
        run.stop()
    }
}
