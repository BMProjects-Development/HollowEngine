package ru.hollowhorizon.hollowengine.addons.narrative.story

import kotlinx.coroutines.CoroutineScope
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptId
import java.util.UUID

/**
 * Whoever a story runs for: the server, an entity or player, or a node. The owner keeps its runs and
 * decides how long they live: a run of a player sleeps while the player is offline, a run of a node while
 * the node does not run.
 */
interface StoryOwner {
    /** Where the runs of this owner execute; it ends when the owner goes away. */
    val scope: CoroutineScope

    val server: MinecraftServer

    /** The entity the stories are about, if the owner has one. */
    val entity: Entity?

    /** A team owner has a provider-qualified ID, independent of any online player. */
    val team: StoryTeamId? get() = null
    val members: Set<UUID> get() = emptySet()

    /** False while a provider is unavailable, rather than a signal that its team has been disbanded. */
    val available: Boolean get() = true

    val description: String get() = entity?.let { "${it.name.string} (${it.uuid})" } ?: "Server"

    /** The context a stage of the run [path] sees. */
    fun context(path: String): StoryContext = StoryContext(this, path)
}

/** What a stage knows about the run it is part of; see [context]. */
class StoryContext internal constructor(val owner: StoryOwner, val run: String, val member: UUID? = null) {
    val server: MinecraftServer get() = owner.server

    /** The team ID and its current confirmed membership; empty for ordinary story owners. */
    val team: StoryTeamId? get() = owner.team
    val teamMembers: Set<UUID> get() = owner.members

    val entity: Entity get() = member?.let { server.playerList.getPlayer(it) ?: throw StoryEntityMissing(it) }
        ?: owner.entity ?: throw StoryException("Story '$run' does not belong to an entity")

    val player: ServerPlayer get() = entity as? ServerPlayer ?: throw StoryException("Story '$run' does not belong to a player")
}

/** The runs of one [owner], by key. */
class StoryRuns(val owner: StoryOwner) {
    private val runs = LinkedHashMap<String, StoryRun>()
    private val restored = LinkedHashSet<StoryRun>()

    /**
     * Starts [block] as the run [key] and returns its handle; a run already going under [key] is returned as it
     * is. [block] must be a lambda written at the call, which the compiler turns into a stage.
     */
    fun launch(key: String, block: @State suspend () -> Unit): StoryHandle<Unit> {
        val lambda = block as? StageLambda
            ?: throw StoryException("launchStory(\"$key\") takes a lambda written in place, not a function value")
        return start(key) { run -> lambda.entry(run) }
    }

    /** Personal fallback of an explicitly provider-qualified story. A normal personal run is never silently adopted. */
    internal fun launchTeamCompatible(provider: String, key: String, block: @State suspend () -> Unit): StoryHandle<Unit> {
        val lambda = block as? StageLambda
            ?: throw StoryException("launchTeamStory(\"$key\") takes a lambda written in place")
        runs[key]?.let { previous ->
            if (previous.teamProvider != provider) throw StoryException("Story '$key' already has another ownership policy")
        }
        return start(key, provider) { run -> lambda.entry(run) }
    }

    internal val personalTeamProviders: Set<String> get() = runs.values.mapNotNull { it.teamProvider }.toSet()

    /** Starts [stage] of the running script [instance] as the run [key], replacing a run already under [key]. */
    fun launch(key: String, instance: String, stage: String): StoryHandle<Unit> {
        checkAvailableForLaunch()
        if (!StoryInstances.hasStage(instance, stage)) throw StoryException("Script '$instance' has no stage '$stage'")
        stop(key)
        return start(key) { run -> StoryFrame(run, instance, stage) }
    }

    /** Starts the `.story` [address] played to [with] as the run [key], replacing a run already under [key]. */
    fun launchScene(key: String, address: String, with: List<ServerPlayer>): StoryHandle<Unit> {
        checkAvailableForLaunch()
        stop(key)
        return start(key) { run -> SceneStage.lambda(address, with).entry(run) }
    }

    /** Stops the run [key]; returns whether there was one. */
    fun stop(key: String): Boolean {
        val run = runs.remove(key) ?: return false
        restored.remove(run)
        if (owner.team != null) run.stopTeamTree() else run.stop()
        return true
    }

    operator fun get(key: String): StoryHandle<Unit>? = runs[key]?.let { StoryHandle(it, null) }

    val keys: Set<String> get() = runs.keys

    /** Everything to save. */
    fun save(): CompoundTag = CompoundTag().apply { runs.forEach { (key, run) -> put(key, run.save()) } }

    /**
     * Restores what [save] wrote and starts it. A story that runs in a script which no longer exists is removed:
     * nothing would ever wake it.
     */
    fun load(tag: CompoundTag) {
        loadSuspended(tag)
        wake()
    }

    /** Read a team's saved runs before checking its membership. Do not start a possibly deleted team. */
    internal fun loadSuspended(tag: CompoundTag) {
        tag.allKeys.filter { it !in runs }.forEach { key ->
            val run = StoryRun.load(this, key, null, tag.getCompound(key))
            if (run.state.done) return@forEach
            runs[key] = run
            restored += run
        }
    }

    /** Wakes every sleeping run once its owner is available. */
    fun wake() {
        if (!owner.available) return
        restored.toList().forEach { run ->
            restored.remove(run)
            val gone = run.tree().flatMap { (it.frames + it.pending).asSequence() }.map { it.instance }.firstOrNull(StoryInstances::isGone)
            when {
                gone != null -> run.discard("its script '$gone' no longer exists")
                run.transitions.failureMessage != null -> Unit // Interrupted jumps need explicit recovery, not an automatic restart.
                run.history.restartPoint != null -> run.transitions.rewind(run.history.restartPoint)
                else -> run.start()
            }
        }
        runs.values.toList().forEach(StoryRun::start)
    }

    internal fun sleepAll(reason: String) = runs.values.toList().forEach { it.transitions.cancel(); it.sleep(reason) }

    internal fun cancelMember(member: UUID) = runs.values.toList().forEach { it.cancelMember(member) }

    /** Joining FTB Teams must not stop arbitrary personal stories or those associated with OPAC. */
    internal fun stopForTeam(provider: String) {
        runs.values.filter { it.teamProvider == provider }.forEach { run ->
            runs.remove(run.name, run)
            restored.remove(run)
            run.stopForTeam()
        }
    }

    internal fun stopTeam() = endAll(StoryRun::stopTeamTree)

    private fun endAll(stop: (StoryRun) -> Unit) {
        val active = runs.values.toList()
        runs.clear()
        restored.clear()
        active.forEach(stop)
    }

    internal fun holds(run: StoryRun): Boolean = runs[run.name] === run

    /** The run at [path]: a story under its key, then its branches by name. */
    internal fun find(path: String): StoryRun? {
        val names = path.split('/')
        return names.drop(1).fold(runs[names.first()] ?: return null) { run, name -> run.children[name] ?: return null }
    }

    internal fun ended(run: StoryRun) {
        if (runs[run.name] === run) runs.remove(run.name)
        restored.remove(run)
    }

    internal fun waitFor(instance: String, run: StoryRun) = StoryWaits.instance(instance, run)

    internal fun waitFor(entity: UUID, run: StoryRun) = StoryWaits.entity(entity, run)

    private fun checkAvailableForLaunch() {
        if (owner.team != null && !owner.available) throw StoryException("Story owner '${owner.description}' is unavailable")
    }

    private fun start(key: String, provider: String? = null, entry: (StoryRun) -> StoryFrame): StoryHandle<Unit> {
        require('/' !in key && key.isNotBlank()) { "A story key must be non-blank and contain no '/': '$key'" }
        runs[key]?.let {
            if (it.teamProvider != provider) throw StoryException("Story '$key' already has another ownership policy")
            return StoryHandle(it, null)
        }
        checkAvailableForLaunch()
        val run = StoryRun(this, key, null).apply { teamProvider = provider }
        run.pending += entry(run)
        run.history.add(key, run, emptyList())
        runs[key] = run
        run.start()
        return StoryHandle(run, null)
    }
}

/** Runs that sleep until a script or an entity they need is back. */
internal object StoryWaits {
    private val instances = HashMap<String, MutableSet<StoryRun>>()
    private val entities = HashMap<UUID, MutableSet<StoryRun>>()

    init {
        StoryInstances.onAvailable { key -> instances.remove(key)?.forEach(StoryRun::start) }
    }

    fun instance(key: String, run: StoryRun) {
        instances.getOrPut(key, ::LinkedHashSet) += run
    }

    fun entity(uuid: UUID, run: StoryRun) {
        entities.getOrPut(uuid, ::LinkedHashSet) += run
    }

    /** The script [id] could not start: the stories waiting for an instance of it go. */
    fun failed(id: ScriptId) {
        instances.keys.filter { StoryInstances.scriptOf(it) == id }.forEach { key ->
            instances.remove(key)?.forEach { it.discard("its script '$key' could not start") }
        }
    }

    fun entityLoaded(uuid: UUID) {
        entities.remove(uuid)?.forEach(StoryRun::start)
    }

    internal fun forget(run: StoryRun) {
        instances.values.removeIf { it.remove(run); it.isEmpty() }
        entities.values.removeIf { it.remove(run); it.isEmpty() }
    }

    fun clear() {
        instances.clear()
        entities.clear()
    }
}
