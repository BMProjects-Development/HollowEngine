package ru.hollowhorizon.hollowengine.common.scripting.nodes

import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.MinecraftServer
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorHidden
import ru.hollowhorizon.hollowengine.common.attachments.editor.ScriptEditorInfo
import ru.hollowhorizon.hollowengine.common.coroutines.runtimeContext
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scripting.annotations.Attach
import ru.hollowhorizon.hollowengine.common.scripting.cache.ScriptFingerprint
import ru.hollowhorizon.hollowengine.common.scripting.compiling.CompiledScript
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptRegistry
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForCompoundNBT
import java.util.*
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Server-only scene component binding a `*.node.kts` script and its persistent state to a [ComponentOwner]
 * ([Scene] or [SceneObject]).
 *
 * The component respects its owning branch's activation: disabling a [SceneObject] or any ancestor suspends the
 * script while keeping [state], re-enabling resumes from that state, and detaching or removing cancels its
 * coroutine scope and runs `onStop`.
 */
@Registerable
@Attach(ComponentOwner::class)
@Serializable
@SerialName("hollowengine:node_script")
@EditorHidden
data class NodeScriptComponent(
    val path: String = "",
    val state: @Serializable(ForCompoundNBT::class) CompoundTag = CompoundTag(),
) : ComponentBehavior {
    override fun bind(owner: ComponentOwner, id: UUID): ComponentLifecycle? =
        if (owner.scene.context.side == LogicalSide.SERVER) ServerNodeScriptRuntime(owner, id, this) else null
}

internal interface RunningNodeHandle {
    val job: Job
    val stopCompletion: CompletableJob
    val fingerprint: ScriptFingerprint.Fingerprint?
    val receiverCount: Int
    fun persist(): CompoundTag
    fun describeEditor(): ScriptEditorInfo
    fun applyEditorValues(values: JsonObject): Boolean
}

internal interface NodeScriptExecutor {
    fun isAvailable(canonicalPath: String): Boolean
    fun isHostReady(owner: ComponentOwner): Boolean
    fun parentScope(owner: ComponentOwner): CoroutineScope?
    fun server(owner: ComponentOwner): MinecraftServer?
    fun start(
        owner: ComponentOwner,
        componentId: UUID,
        canonicalPath: String,
        saved: CompoundTag,
        entry: String?,
        compiled: CompiledScript?,
    ): RunningNodeHandle?
}

private object DefaultNodeScriptExecutor : NodeScriptExecutor {
    override fun isAvailable(canonicalPath: String): Boolean =
        ScriptRegistry.source(ScriptRegistry.parse(canonicalPath).namespace) != null

    override fun isHostReady(owner: ComponentOwner): Boolean {
        if (owner !is SceneObject) return true
        val entity = owner.scene.context.capability(Entity::class) ?: return true
        if (entity.level().isClientSide) return false
        return entity.level().getEntity(entity.id) === entity || AttachmentRegistry.isPromoted(entity)
    }

    override fun server(owner: ComponentOwner): MinecraftServer? =
        owner.scene.context.capability(MinecraftServer::class) ?: owner.scene.context.capability(Entity::class)?.server

    override fun parentScope(owner: ComponentOwner): CoroutineScope? =
        owner.scene.context.capability(CoroutineScope::class) ?: server(owner)?.runtimeContext?.scope

    override fun start(
        owner: ComponentOwner,
        componentId: UUID,
        canonicalPath: String,
        saved: CompoundTag,
        entry: String?,
        compiled: CompiledScript?,
    ): RunningNodeHandle? {
        val server = server(owner) ?: return null
        val parentScope = parentScope(owner) ?: return null
        val scriptId = ScriptRegistry.parse(canonicalPath)
        val receivers = when (owner) {
            is Scene -> when (val target = NodeAttachTargets.of(scriptId)) {
                NodeAttachTargets.AttachTarget.None, NodeAttachTargets.AttachTarget.Unknown -> listOf(server)
                is NodeAttachTargets.AttachTarget.Host -> {
                    val type = target.type
                    if (type != null && type.isInstance(owner)) {
                        listOf(server, owner)
                    } else {
                        HollowEngine.LOGGER.error(
                            "Cannot run node '{}' on scene: incompatible @file:Attach target",
                            canonicalPath,
                        )
                        return null
                    }
                }
            }

            is SceneObject -> {
                val receiver = NodeAttachTargets.resolveReceiver(scriptId, owner)
                if (receiver == null) {
                    HollowEngine.LOGGER.error(
                        "Cannot attach node '{}' to scene object '{}': incompatible @file:Attach target",
                        canonicalPath,
                        owner.name,
                    )
                    return null
                }
                listOf(server, receiver)
            }

            else -> {
                HollowEngine.LOGGER.error(
                    "Cannot attach node '{}' to unsupported component owner {}",
                    canonicalPath,
                    owner::class.simpleName,
                )
                return null
            }
        }
        val script = buildNode(
            owner = owner,
            componentId = componentId,
            server = server,
            parentScope = parentScope,
            path = canonicalPath,
            saved = saved,
            entry = entry,
            receivers = receivers,
            compiled = compiled,
        ) ?: return null
        return DefaultRunningNodeHandle(script, receivers.size)
    }
}

private class DefaultRunningNodeHandle(
    private val script: NodeScript,
    override val receiverCount: Int,
) : RunningNodeHandle {
    override val job: Job get() = script.coroutineContext.job
    override val stopCompletion: CompletableJob get() = script.binding.stop.completion
    override val fingerprint: ScriptFingerprint.Fingerprint? get() = script.binding.fingerprint

    override fun persist(): CompoundTag = RunningNode(script).persist(script.server)
    override fun describeEditor(): ScriptEditorInfo = script.editor.describe(script.path)
    override fun applyEditorValues(values: JsonObject): Boolean = script.editor.apply(values)
}

/** Server runtime managing one [NodeScriptComponent] attached to [owner]. */
class ServerNodeScriptRuntime(
    internal val owner: ComponentOwner,
    internal val id: UUID,
    initial: NodeScriptComponent,
) : ComponentLifecycle {
    private val executor: NodeScriptExecutor
        get() = owner.scene.context.capability(NodeScriptExecutor::class) ?: DefaultNodeScriptExecutor

    private val coordinator: SceneScriptCoordinator
        get() = SceneNodeScriptRuntime.coordinator(owner.scene) {
            executor.parentScope(owner) ?: INACTIVE_SCOPE
        }

    internal var canonicalPath: String = normalizePath(initial.path)
        private set

    private var savedState: CompoundTag = initial.state.copy()
    private var lastAppliedState: CompoundTag = initial.state.copy()
    private var running: RunningNodeHandle? = null
    private var pendingEntry: String? = null
    private var pendingCompiled: CompiledScript? = null
    private var discardOnStartFailure = false
    private var active = false
    private var waitingForLevel = false
    private var dormant = false

    internal var isDisposed = false
        private set

    internal var lastStartSucceeded = true
        private set

    internal val isRunning: Boolean
        get() = running != null

    internal val isStarting: Boolean
        get() = canonicalPath.isNotBlank() && coordinator.isPending(owner, canonicalPath)

    internal val isStopping: Boolean
        get() = canonicalPath.isNotBlank() && coordinator.isStopping(owner, canonicalPath)

    internal val isRunningOrPending: Boolean
        get() = running != null || isStarting

    internal fun setInitialLaunch(
        entry: String?,
        compiled: CompiledScript? = null,
        discardOnFailure: Boolean = false,
    ) {
        pendingEntry = entry
        pendingCompiled = compiled
        discardOnStartFailure = discardOnFailure
    }

    override fun attach(owner: ComponentOwner, id: UUID) {
        SceneNodeScriptRuntime.register(this)
    }

    override fun activate() {
        active = true
        if (canonicalPath.isBlank()) return
        if (!executor.isHostReady(owner)) {
            waitingForLevel = true
            lastStartSucceeded = true
            return
        }
        waitingForLevel = false
        val compiled = pendingCompiled
        pendingCompiled = null
        startIfPossible(compiled = compiled)
    }

    override fun change(value: Any) {
        val spec = value as? NodeScriptComponent ?: return
        val nextPath = normalizePath(spec.path)
        if (nextPath == canonicalPath && spec.state == lastAppliedState) return

        val previousPath = canonicalPath
        val previousRunning = running
        if (previousPath.isNotBlank()) {
            val previousKey = SceneNodeScriptRuntime.lifecycleKey(owner, previousPath)
            coordinator.lifecycle.cancelStart(previousKey)
            running = null
            if (previousRunning != null) {
                coordinator.lifecycle.stop(previousKey, previousRunning.job, previousRunning.stopCompletion)
            }
        } else {
            running = null
        }

        canonicalPath = nextPath
        lastAppliedState = spec.state.copy()
        savedState = spec.state.copy()
        dormant = false
        coordinator.notifyChanged()

        if (active && canonicalPath.isNotBlank()) {
            if (!executor.isHostReady(owner)) {
                waitingForLevel = true
            } else {
                waitingForLevel = false
                startIfPossible(compiled = null)
            }
        }
    }

    override fun suspend() {
        active = false
        waitingForLevel = false
        if (canonicalPath.isNotBlank()) {
            coordinator.lifecycle.cancelStart(SceneNodeScriptRuntime.lifecycleKey(owner, canonicalPath))
        }
        val current = running ?: run {
            coordinator.notifyChanged()
            return
        }
        running = null
        captureRunningState(current)
        if (canonicalPath.isNotBlank()) {
            coordinator.lifecycle.stop(
                SceneNodeScriptRuntime.lifecycleKey(owner, canonicalPath),
                current.job,
                current.stopCompletion,
            )
        } else {
            current.job.cancel()
        }
        coordinator.notifyChanged()
    }

    override fun remove() {
        isDisposed = true
        val key = canonicalPath.takeIf(String::isNotBlank)?.let { SceneNodeScriptRuntime.lifecycleKey(owner, it) }
        if (key != null) coordinator.lifecycle.cancelStart(key)
        running?.let { current ->
            running = null
            if (key != null) {
                coordinator.lifecycle.stop(key, current.job, current.stopCompletion)
            } else {
                current.job.cancel()
            }
        }
        SceneNodeScriptRuntime.unregister(this)
        coordinator.notifyChanged()
    }

    override fun persistValue(current: Any): Any {
        val currentComponent = current as? NodeScriptComponent ?: NodeScriptComponent(canonicalPath)
        val latest = running?.let { handle ->
            runCatching {
                handle.persist().copy()
            }.onFailure { HollowEngine.LOGGER.error("Error while saving node script '$canonicalPath'", it) }.getOrNull()
        } ?: savedState.copy()
        savedState = latest.copy()
        return currentComponent.copy(path = canonicalPath, state = latest)
    }

    internal fun activatePending() {
        if (!active || !waitingForLevel || isDisposed || canonicalPath.isBlank()) return
        if (!executor.isHostReady(owner)) return
        waitingForLevel = false
        val compiled = pendingCompiled
        pendingCompiled = null
        startIfPossible(compiled = compiled)
    }

    internal fun restart(): Boolean {
        if (!active || isDisposed || canonicalPath.isBlank() || !executor.isHostReady(owner)) return false
        val current = running ?: return false
        return restartHandle(current, compiled = null)
    }

    internal fun reloadChanged(plan: NodeReloadPlan) {
        if (!active || waitingForLevel || isDisposed || canonicalPath.isBlank()) return
        val current = running
        val expectedReceivers = current?.receiverCount ?: defaultExpectedReceivers(owner, canonicalPath)
        if (current != null) {
            plan.replacement(canonicalPath, current.fingerprint, expectedReceivers = expectedReceivers)
                ?.let { compiled ->
                    restartHandle(current, compiled)
                }
            return
        }
        if (dormant) {
            plan.replacement(canonicalPath, null, expectedReceivers = expectedReceivers)?.let { compiled ->
                startIfPossible(compiled)
            }
        }
    }

    internal fun suspendNamespace(namespace: String) {
        if (canonicalPath.isBlank() || ScriptRegistry.parse(canonicalPath).namespace != namespace) return
        val key = SceneNodeScriptRuntime.lifecycleKey(owner, canonicalPath)
        coordinator.lifecycle.cancelStart(key)
        val current = running
        if (current != null) {
            running = null
            captureRunningState(current)
            dormant = true
            coordinator.lifecycle.stop(key, current.job, current.stopCompletion)
        } else if (active) {
            dormant = true
        }
        coordinator.notifyChanged()
    }

    internal fun resumeNamespace(namespace: String) {
        if (!dormant || !active || waitingForLevel || isDisposed || canonicalPath.isBlank()) return
        if (ScriptRegistry.parse(canonicalPath).namespace != namespace) return
        dormant = false
        startIfPossible(compiled = null)
    }

    internal fun describeEditor(): ScriptEditorInfo? = running?.describeEditor()

    internal fun applyEditorValues(values: JsonObject): Boolean {
        val current = running ?: return false
        return !current.applyEditorValues(values) || restartHandle(current, compiled = null)
    }

    internal fun belongsToServer(server: MinecraftServer): Boolean = executor.server(owner) === server

    private fun startIfPossible(compiled: CompiledScript?): Boolean {
        if (canonicalPath.isBlank() || !active || isDisposed) return false
        if (compiled == null && !executor.isAvailable(canonicalPath)) {
            dormant = true
            discardOnStartFailure = false
            pendingEntry = null
            lastStartSucceeded = true
            coordinator.notifyChanged()
            return true
        }
        dormant = false
        val entry = pendingEntry
        pendingEntry = null
        val discardOnFailure = discardOnStartFailure
        discardOnStartFailure = false
        val snapshot = savedState.copy()
        var accepted = true
        coordinator.lifecycle.start(SceneNodeScriptRuntime.lifecycleKey(owner, canonicalPath)) {
            accepted = startNow(snapshot, entry, compiled, discardOnFailure)
        }
        lastStartSucceeded = accepted
        return accepted
    }

    private fun restartHandle(current: RunningNodeHandle, compiled: CompiledScript?): Boolean {
        val saved = runCatching {
            current.persist().copy()
        }.onFailure { HollowEngine.LOGGER.error("Error while restarting node script '$canonicalPath'", it) }.getOrNull()
            ?: return false

        savedState = saved.copy()
        running = null
        val key = SceneNodeScriptRuntime.lifecycleKey(owner, canonicalPath)
        coordinator.lifecycle.stop(key, current.job, current.stopCompletion)
        var accepted = true
        coordinator.lifecycle.start(key) {
            val latest = runCatching {
                current.persist().copy()
            }.onFailure { HollowEngine.LOGGER.error("Error while saving stopped node '$canonicalPath'", it) }
                .getOrDefault(saved)
            savedState = latest.copy()
            accepted = startNow(latest, entry = null, compiled = compiled, discardOnFailure = false)
            lastStartSucceeded = accepted
        }
        lastStartSucceeded = accepted
        coordinator.notifyChanged()
        return accepted
    }

    private fun startNow(
        saved: CompoundTag,
        entry: String?,
        compiled: CompiledScript?,
        discardOnFailure: Boolean,
    ): Boolean {
        if (!active || isDisposed || owner.isRemoved || owner.scene.isClosed) return false
        val handle = runCatching {
            executor.start(owner, id, canonicalPath, saved.copy(), entry, compiled)
        }.onFailure {
            HollowEngine.LOGGER.error("Error while starting node '$canonicalPath' on '${owner.describeOwner()}'", it)
        }.getOrNull()
        if (handle == null) {
            if (discardOnFailure) {
                HollowEngine.LOGGER.error(
                    "Node '{}' is removed from '{}': it could not start",
                    canonicalPath,
                    owner.describeOwner(),
                )
                if (!owner.isRemoved && !owner.scene.isClosed && owner.component(id) != null) {
                    runCatching { owner.detach(id) }
                }
            }
            coordinator.notifyChanged()
            return false
        }
        dormant = false
        running = handle
        coordinator.notifyChanged()
        return true
    }

    private fun captureRunningState(current: RunningNodeHandle) {
        runCatching {
            savedState = current.persist().copy()
        }.onFailure { HollowEngine.LOGGER.error("Error while saving node script '$canonicalPath'", it) }
    }

    private fun defaultExpectedReceivers(owner: ComponentOwner, canonicalPath: String): Int {
        if (owner !is Scene) return 2
        val target = NodeAttachTargets.of(ScriptRegistry.parse(canonicalPath))
        return if (target is NodeAttachTargets.AttachTarget.Host) 2 else 1
    }

    private fun ComponentOwner.describeOwner(): String = when (this) {
        is Scene -> "scene"
        is SceneObject -> name
        else -> this::class.simpleName ?: "owner"
    }

    private fun normalizePath(path: String): String =
        path.takeIf(String::isNotBlank)?.let(::canonicalNodePath).orEmpty()

    private companion object {
        val INACTIVE_SCOPE: CoroutineScope = CoroutineScope(Job().apply { cancel() })
    }
}

internal class SceneScriptCoordinator(scopeSupplier: () -> CoroutineScope) {
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    val lifecycle = NodeLifecycle(::notifyChanged, scopeSupplier)

    fun onExecutionChanged(listener: () -> Unit) {
        listeners += listener
    }

    fun notifyChanged() {
        for (listener in listeners) {
            listener()
        }
    }

    fun isPending(owner: ComponentOwner, canonicalPath: String): Boolean =
        lifecycle.isPending(SceneNodeScriptRuntime.lifecycleKey(owner, canonicalPath))

    fun isStopping(owner: ComponentOwner, canonicalPath: String): Boolean =
        lifecycle.isStopping(SceneNodeScriptRuntime.lifecycleKey(owner, canonicalPath))

    fun pendingPaths(owner: ComponentOwner): Set<String> {
        val prefix = SceneNodeScriptRuntime.ownerKeyPrefix(owner)
        return lifecycle.pendingPaths().mapNotNullTo(LinkedHashSet()) { key ->
            key.removePrefix(prefix).takeIf { key.startsWith(prefix) }
        }
    }

    fun stoppingPaths(owner: ComponentOwner): Set<String> {
        val prefix = SceneNodeScriptRuntime.ownerKeyPrefix(owner)
        return lifecycle.stoppingPaths().mapNotNullTo(LinkedHashSet()) { key ->
            key.removePrefix(prefix).takeIf { key.startsWith(prefix) }
        }
    }
}

/** Tracks live [ServerNodeScriptRuntime] and per-[Scene] script coordination across scenes and scene objects. */
internal object SceneNodeScriptRuntime {
    private val runtimes = CopyOnWriteArraySet<ServerNodeScriptRuntime>()
    private val coordinators = Collections.synchronizedMap(WeakHashMap<Scene, SceneScriptCoordinator>())

    fun coordinator(scene: Scene, scopeSupplier: (() -> CoroutineScope)? = null): SceneScriptCoordinator =
        synchronized(coordinators) {
            coordinators.getOrPut(scene) {
                SceneScriptCoordinator(scopeSupplier ?: {
                    scene.context.capability(CoroutineScope::class)
                        ?: scene.context.capability(MinecraftServer::class)?.runtimeContext?.scope
                        ?: DEFAULT_INACTIVE_SCOPE
                })
            }
        }

    fun coordinatorOrNull(scene: Scene): SceneScriptCoordinator? = synchronized(coordinators) { coordinators[scene] }

    fun ownerKeyPrefix(owner: ComponentOwner): String = when (owner) {
        is Scene -> "scene:"
        else -> "owner:${System.identityHashCode(owner)}:"
    }

    fun lifecycleKey(owner: ComponentOwner, canonicalPath: String): String = "${ownerKeyPrefix(owner)}$canonicalPath"

    fun register(runtime: ServerNodeScriptRuntime) {
        runtimes += runtime
    }

    fun unregister(runtime: ServerNodeScriptRuntime) {
        runtimes -= runtime
    }

    fun onExecutionChanged(scene: Scene, listener: () -> Unit) {
        coordinator(scene).onExecutionChanged(listener)
    }

    fun activatePending(entity: Entity) {
        val scene = entity.sceneObjectOrNull?.scene ?: return
        activatePending(scene)
    }

    fun activatePending(scene: Scene) {
        for (runtime in runtimes) {
            if (!runtime.isDisposed && runtime.owner.scene === scene) {
                runtime.activatePending()
            }
        }
    }

    fun reloadChanged(server: MinecraftServer, plan: NodeReloadPlan) {
        for (runtime in runtimes) {
            if (!runtime.isDisposed && runtime.belongsToServer(server)) {
                runtime.reloadChanged(plan)
            }
        }
    }

    fun suspendNamespace(namespace: String) {
        for (runtime in runtimes) {
            if (!runtime.isDisposed) {
                runtime.suspendNamespace(namespace)
            }
        }
    }

    fun resumeNamespace(namespace: String) {
        for (runtime in runtimes) {
            if (!runtime.isDisposed) {
                runtime.resumeNamespace(namespace)
            }
        }
    }

    private val DEFAULT_INACTIVE_SCOPE: CoroutineScope = CoroutineScope(Job().apply { cancel() })
}
