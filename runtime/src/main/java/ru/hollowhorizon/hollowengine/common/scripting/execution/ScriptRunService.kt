package ru.hollowhorizon.hollowengine.common.scripting.execution

import kotlinx.coroutines.*
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.Player
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.coroutines.dispatcher
import ru.hollowhorizon.hollowengine.common.coroutines.runtimeContext
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.entity.player.PlayerEvent
import ru.hollowhorizon.hollowengine.common.network.ScriptExecutionState
import ru.hollowhorizon.hollowengine.common.network.ScriptExecutionStatePacket
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scripting.DefaultScriptDefinitions
import ru.hollowhorizon.hollowengine.common.scripting.ScriptLoader
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScript
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScriptRuntime
import ru.hollowhorizon.hollowengine.common.scripting.nodes.nodeSave
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptId
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptRegistry
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * Runs scripts from the editor and tells authorized players what is running, including nodes started
 * by commands, reloads and world restoration. Owned by the server thread.
 */
class ScriptRunService(
    private val server: MinecraftServer,
    scope: CoroutineScope,
    private val scene: Scene,
) {
    private var disposed = false
    private var synchronizationScheduled = false
    private val tracker = ScriptRunTracker(scope, ::requestSynchronize)
    private val failures = mutableMapOf<String, String>()
    private val updates = ScriptExecutionUpdates<ServerPlayer, ScriptExecutionState>(ScriptExecutionState())

    init {
        NodeScriptRuntime.onExecutionChanged(scene, ::requestSynchronize)
    }

    fun dispose() {
        disposed = true
    }

    /**
     * Sends what changed once the current server task finishes. Change hooks call this from inside
     * node and job transitions, so the update never reads state that is halfway through changing, and a
     * burst of changes becomes one packet.
     */
    fun requestSynchronize() {
        if (disposed || synchronizationScheduled) return
        synchronizationScheduled = true
        server.dispatcher.dispatch(EmptyCoroutineContext, Runnable {
            synchronizationScheduled = false
            synchronize()
        })
    }

    private fun synchronize() {
        if (disposed) return
        val paths = tracker.paths() + NodeScriptRuntime.executionPaths(scene) + failures.keys
        val current = paths.associateWith { ScriptExecutionState(status(it), failure(it)) }
        val players = server.playerList.players.filterTo(HashSet(), ServerPlayer::canControlServerScripts)
        updates.synchronize(current, players) { player, allowed, reset, states ->
            if (player in server.playerList.players) ScriptExecutionStatePacket(states, allowed, reset).send(player)
        }
    }

    fun status(raw: String): ScriptExecutionStatus {
        val path = ScriptRegistry.display(ScriptRegistry.parse(raw))
        val compiling = tracker.status(path)
        if (compiling != ScriptExecutionStatus.IDLE) return compiling
        return when {
            NodeScriptRuntime.isStopping(scene, path) -> ScriptExecutionStatus.STOPPING
            NodeScriptRuntime.isStarting(scene, path) -> ScriptExecutionStatus.STARTING
            NodeScriptRuntime.contains(scene, path) -> ScriptExecutionStatus.RUNNING
            else -> ScriptExecutionStatus.IDLE
        }
    }

    fun failure(raw: String): String? = failures[ScriptRegistry.display(ScriptRegistry.parse(raw))]

    fun executePlain(id: ScriptId): Result<Any?> {
        val path = ScriptRegistry.display(id)
        return runCatching {
            require(DefaultScriptDefinitions.providerFor(id.path)?.baseClass == "kotlin.Any") { "Not a plain script: $path" }
            tracker.execute(path) {
                failures.remove(path)
                ScriptLoader.execute<Any?>(id).getOrThrow()
            }
        }.onFailure {
            failures[path] = it.message ?: it.javaClass.simpleName
            requestSynchronize()
        }
    }

    fun start(raw: String, state: String? = null) {
        start(raw, state, requester = null)
    }

    internal fun start(raw: String, state: String?, requester: ServerPlayer?) {
        val id = ScriptRegistry.parse(raw)
        val path = ScriptRegistry.display(id)
        if (status(path) != ScriptExecutionStatus.IDLE) return
        val provider = DefaultScriptDefinitions.providerFor(id.path) ?: error("Unsupported script: $path")
        val node = provider.baseClass == NodeScript::class.qualifiedName
        require(node || provider.baseClass == "kotlin.Any") { "This script type cannot be started from the editor" }
        require(state == null || node) { "Only node scripts have states" }
        failures.remove(path)
        tracker.start(path) execute@{
            try {
                val compiled = withContext(Dispatchers.IO) { ScriptLoader.compile(id).getOrThrow() }
                coroutineContext.ensureActive()
                if (requester?.canControlServerScripts() == false) return@execute
                tracker.markRunning(path)
                if (node) {
                    require(!compiled.isClientSide) { "A client node needs a client scene or an entity binding" }
                    require(compiled.implicitReceiverCount == 0) { "An attached node needs its declared host" }
                    if (NodeScriptRuntime.contains(scene, path) || NodeScriptRuntime.isStopping(
                            scene,
                            path
                        )
                    ) return@execute
                    NodeScriptRuntime.start(
                        owner = scene,
                        path = path,
                        saved = nodeSave(null),
                        entry = state,
                        compiled = compiled,
                        discardOnFailure = true,
                    )
                    check(NodeScriptRuntime.contains(scene, path)) { "Node initialization failed; see the server log" }
                } else ScriptLoader.executeCompiled<Any?>(id, precompiled = compiled).getOrThrow()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                failures[path] = failure.message ?: failure.javaClass.simpleName
                HollowEngine.LOGGER.error("Could not run script '{}' from the editor", path, failure)
            }
        }
    }

    fun stop(raw: String) {
        val path = ScriptRegistry.display(ScriptRegistry.parse(raw))
        tracker.stop(path)
        NodeScriptRuntime.detach(scene, path)
    }
}

/** Joining, leaving and op or deop change who receives the run states. */
@SubscribeEvent
fun onPlayerJoinSynchronizeScriptRuns(event: PlayerEvent.Join) {
    event.player.requestScriptRunsSynchronize()
}

@SubscribeEvent
fun onPlayerLeaveSynchronizeScriptRuns(event: PlayerEvent.Leave) {
    event.player.requestScriptRunsSynchronize()
}

@SubscribeEvent
fun onPermissionsSynchronizeScriptRuns(event: PlayerEvent.PermissionsChanged) {
    event.player.requestScriptRunsSynchronize()
}

private fun Player.requestScriptRunsSynchronize() {
    if (this is ServerPlayer) server.runtimeContext.scriptRuns.requestSynchronize()
}
