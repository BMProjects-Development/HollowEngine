package ru.hollowhorizon.hollowengine.common.scripting.nodes

import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.serialization.SerialName
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonObject
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.MinecraftServer
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorHidden
import ru.hollowhorizon.hollowengine.common.attachments.editor.ScriptEditorInfo
import ru.hollowhorizon.hollowengine.common.coroutines.runtimeContext
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scripting.cache.ScriptFingerprint
import ru.hollowhorizon.hollowengine.common.scripting.compiling.CompiledScript
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptRegistry
import java.util.*

internal const val NODE_SCRIPT_ID = "hollowengine:node_script"

/**
 * Server-only scene component binding a `*.node.kts` script and its persistent state to a [ComponentOwner]
 * ([Scene] or [SceneObject]).
 *
 * The component respects its owning branch's activation: disabling a [SceneObject] or any ancestor suspends the
 * active scope while retaining the script instance. Re-enabling waits for cleanup and replays subscriptions.
 * The serialized state is used for world saves, transfers and replacement of the script.
 */
@Registerable
@AllowMultiple
@RequiresCapability(ComponentOwner::class)
@Runtime(ServerNodeScriptRuntime::class, LogicalSide.SERVER)
@SerialName(NODE_SCRIPT_ID)
@EditorHidden
open class NodeScriptComponent(
    var path: String = "",
    @Transient
    var state: CompoundTag = CompoundTag(),
) : Component()

internal interface RunningNodeHandle {
    val component: Component? get() = null
    val job: Job
    val stopCompletion: CompletableJob
    val fingerprint: ScriptFingerprint.Fingerprint?
    val receiverCount: Int
    fun pause()
    fun resume(parentScope: CoroutineScope)
    fun destroy()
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
        val entity = owner.scene.extensionOrNull(Entity::class) ?: return true
        if (entity.level().isClientSide) return false
        return entity.level().getEntity(entity.id) === entity || AttachmentRegistry.isPromoted(entity)
    }

    override fun server(owner: ComponentOwner): MinecraftServer? =
        owner.scene.extensionOrNull(MinecraftServer::class)

    override fun parentScope(owner: ComponentOwner): CoroutineScope? =
        owner.scene.extensionOrNull(CoroutineScope::class) ?: server(owner)?.runtimeContext?.scope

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

internal class DefaultRunningNodeHandle(
    private val script: NodeScript,
    override val receiverCount: Int,
) : RunningNodeHandle {
    override val component: Component get() = script
    override val job: Job get() = script.coroutineContext.job
    override val stopCompletion: CompletableJob get() = script.binding.stop.completion
    override val fingerprint: ScriptFingerprint.Fingerprint? get() = script.binding.fingerprint

    override fun pause() {
        script.disableComponent()
        script.sections.pause()
    }

    override fun resume(parentScope: CoroutineScope) = script.resumeNode(parentScope)

    override fun destroy() {
        stopCompletion.invokeOnCompletion { script.destroyComponent() }
    }

    override fun persist(): CompoundTag = script.persist()
    override fun describeEditor(): ScriptEditorInfo = script.editor.describe(script.path)
    override fun applyEditorValues(values: JsonObject): Boolean = script.editor.apply(values)
}

/** Server runtime implementation of [NodeScriptComponent]. */
class ServerNodeScriptRuntime : NodeScriptComponent() {
    private val executor: NodeScriptExecutor
        get() = owner.scene.extensionOrNull(NodeScriptExecutor::class) ?: DefaultNodeScriptExecutor

    private val coordinator: SceneScriptCoordinator
        get() = SceneNodeScriptRuntime.coordinator(owner.scene) {
            executor.parentScope(owner) ?: INACTIVE_SCOPE
        }

    internal var canonicalPath: String = ""
        private set

    private var savedState: CompoundTag = CompoundTag()
    private var lastAppliedState: CompoundTag = CompoundTag()
    private var instance: RunningNodeHandle? = null
    internal val component: Component? get() = instance?.component
    private var fieldBinding: ComponentBinding? = null
    private val store: SceneComponentStore
        get() = when (val currentOwner = owner) {
            is Scene -> currentOwner.componentSet
            is SceneObject -> currentOwner.componentSet
            else -> error("Unsupported script owner")
        }
    private var pendingEntry: String? = null
    private var pendingCompiled: CompiledScript? = null
    private var discardOnStartFailure = false
    private var waitingForLevel = false
    private var dormant = false

    internal var isDisposed = false
        private set

    internal var lastStartSucceeded = true
        private set

    internal fun setInitialLaunch(
        entry: String?,
        compiled: CompiledScript? = null,
        discardOnFailure: Boolean = false,
    ) {
        pendingEntry = entry
        pendingCompiled = compiled
        discardOnStartFailure = discardOnFailure
    }

    override fun onAwake() {
        canonicalPath = normalizePath(path)
        if (savedState.isEmpty && !state.isEmpty) {
            savedState = state.copy()
            lastAppliedState = state.copy()
        }
        SceneNodeScriptRuntime.register(this)
    }

    override fun onEnable() {
        activateCurrent(pendingCompiled)
    }

    override fun onChanged(paths: Set<SchemaPath>) {
        val nextPath = normalizePath(path)
        if (nextPath == canonicalPath && state == lastAppliedState) return

        stopRunning()
        pendingCompiled = null
        canonicalPath = nextPath
        lastAppliedState = state.copy()
        savedState = state.copy()
        dormant = false
        coordinator.notifyChanged()
        if (isActive) activateCurrent(compiled = null)
    }

    override fun onDisable() {
        waitingForLevel = false
        lifecycleKey()?.let(coordinator.lifecycle::cancelStart)
        val current = instance ?: run {
            coordinator.notifyChanged()
            return
        }
        stopHandle(lifecycleKey(), current, retain = true)
        coordinator.notifyChanged()
    }

    override fun onDestroy() {
        isDisposed = true
        stopRunning()
        SceneNodeScriptRuntime.unregister(this)
        coordinator.notifyChanged()
    }

    override fun onSave(tag: CompoundTag) {
        val latest = instance?.let { persistSafely(it, "saving") } ?: savedState.copy()
        savedState = latest.copy()
        if (latest.allKeys.any { latest.get(it) !is CompoundTag || !latest.getCompound(it).isEmpty }) {
            for (key in latest.allKeys) latest.get(key)?.let { tag.put(key, it.copy()) }
            val scriptPath = canonicalPath.ifBlank { normalizePath(path) }
            if (scriptPath.isNotBlank()) tag.putString(SCRIPT_PATH_KEY, scriptPath)
        }
    }

    override fun onLoad(tag: CompoundTag) {
        val currentPath = canonicalPath.ifBlank { normalizePath(path) }
        val savedPath = tag.getString(SCRIPT_PATH_KEY)
        if (savedPath.isNotBlank() && currentPath.isNotBlank() && savedPath != currentPath) {
            HollowEngine.LOGGER.warn("Ignoring incompatible node script state for '{}' (saved '{}')", currentPath, savedPath)
            return
        }
        val restored = tag.copy().apply { remove(SCRIPT_PATH_KEY) }
        savedState = restored
        lastAppliedState = restored.copy()
        state = restored.copy()
    }

    internal fun activatePending() {
        if (!isActive || !waitingForLevel || isDisposed || canonicalPath.isBlank()) return
        if (!executor.isHostReady(owner)) return
        waitingForLevel = false
        val compiled = pendingCompiled
        pendingCompiled = null
        startIfPossible(compiled = compiled)
    }

    internal fun reloadChanged(plan: NodeReloadPlan) {
        if (isDisposed || canonicalPath.isBlank()) return
        val current = instance
        if (current == null && pendingCompiled == null && !dormant) return
        val expectedReceivers = current?.receiverCount ?: defaultExpectedReceivers(owner, canonicalPath)
        val compiled =
            plan.replacement(canonicalPath, current?.fingerprint ?: pendingCompiled?.fingerprint, expectedReceivers)
                ?: return
        if (current != null) {
            if (isActive && !waitingForLevel && current.job.isActive) {
                restartHandle(current, compiled)
                return
            }
            savedState = persistSafely(current, "reloading") ?: return
            stopRunning()
        }
        pendingCompiled = compiled
        if (isActive) activateCurrent(compiled)
    }

    internal fun suspendNamespace(namespace: String) {
        if (canonicalPath.isBlank() || ScriptRegistry.parse(canonicalPath).namespace != namespace) return
        pendingCompiled = null
        val key = SceneNodeScriptRuntime.lifecycleKey(owner, canonicalPath)
        coordinator.lifecycle.cancelStart(key)
        val current = instance
        if (current != null) {
            persistSafely(current, "saving")?.let { savedState = it }
            dormant = true
            stopHandle(key, current)
        } else if (isActive) {
            dormant = true
        }
        coordinator.notifyChanged()
    }

    internal fun resumeNamespace(namespace: String) {
        if (!dormant || !isActive || waitingForLevel || isDisposed || canonicalPath.isBlank()) return
        if (ScriptRegistry.parse(canonicalPath).namespace != namespace) return
        dormant = false
        startIfPossible(compiled = null)
    }

    internal fun describeEditor(): ScriptEditorInfo? = instance?.takeIf { it.job.isActive }?.describeEditor()

    internal fun applyEditorValues(values: JsonObject): Boolean {
        val current = instance?.takeIf { it.job.isActive } ?: return false
        val restart = try {
            current.applyEditorValues(values)
        } catch (invalid: IllegalArgumentException) {
            HollowEngine.LOGGER.warn("Invalid editor fields for node '{}'", canonicalPath, invalid)
            return false
        }
        return !restart || restartHandle(current, compiled = null)
    }

    internal fun belongsToServer(server: MinecraftServer): Boolean = executor.server(owner) === server

    private fun activateCurrent(compiled: CompiledScript?) {
        if (canonicalPath.isBlank()) return
        if (!executor.isHostReady(owner)) {
            waitingForLevel = true
            pendingCompiled = compiled
            lastStartSucceeded = true
            return
        }
        waitingForLevel = false
        pendingCompiled = null
        startIfPossible(compiled)
    }

    private fun startIfPossible(compiled: CompiledScript?): Boolean {
        if (canonicalPath.isBlank() || !isActive || isDisposed) return false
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
        var accepted = true
        coordinator.lifecycle.start(SceneNodeScriptRuntime.lifecycleKey(owner, canonicalPath)) {
            val retained = instance
            accepted = if (retained == null) startNow(savedState, entry, compiled, discardOnFailure)
            else resumeNow(retained)
            lastStartSucceeded = accepted
        }
        lastStartSucceeded = accepted
        return accepted
    }

    private fun resumeNow(current: RunningNodeHandle): Boolean {
        if (!isActive || isDisposed || owner.isRemoved || owner.scene.isClosed) return false
        val parent = executor.parentScope(owner) ?: return false
        return try {
            current.resume(parent)
            coordinator.notifyChanged()
            true
        } catch (failure: Exception) {
            HollowEngine.LOGGER.error("Cannot reactivate node '$canonicalPath'", failure)
            persistSafely(current, "recovering")?.let { savedState = it }
            stopRunning()
            false
        }
    }

    private fun restartHandle(current: RunningNodeHandle, compiled: CompiledScript?): Boolean {
        val saved = persistSafely(current, "restarting") ?: return false
        savedState = saved.copy()
        val key = SceneNodeScriptRuntime.lifecycleKey(owner, canonicalPath)
        var latest = saved
        stopHandle(key, current) {
            latest = persistSafely(current, "saving stopped node") ?: saved
        }
        var accepted = true
        coordinator.lifecycle.start(key) {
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
        if (!isActive || isDisposed || owner.isRemoved || owner.scene.isClosed) return false
        val handle = runCatching {
            executor.start(owner, componentId, canonicalPath, saved.copy(), entry, compiled)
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
                if (!owner.isRemoved && !owner.scene.isClosed && owner.component(componentId) != null) {
                    runCatching { owner.detach(componentId) }
                }
            }
            coordinator.notifyChanged()
            return false
        }
        dormant = false
        instance = handle
        handle.component?.let { component ->
            try {
                fieldBinding = store.bindRuntime(componentId, component)
            } catch (failure: Exception) {
                stopHandle(lifecycleKey(), handle)
                throw failure
            }
            store.runtimeChanged(componentId)
        }
        coordinator.notifyChanged()
        return true
    }

    private fun stopRunning() {
        val key = lifecycleKey()
        if (key != null) coordinator.lifecycle.cancelStart(key)
        instance?.let { current -> stopHandle(key, current) }
    }

    private fun stopHandle(
        key: String?, current: RunningNodeHandle, retain: Boolean = false, afterStop: (() -> Unit)? = null,
    ) {
        if (!retain) {
            instance = null
            val previous = fieldBinding
            fieldBinding = null
            current.stopCompletion.invokeOnCompletion {
                try {
                    afterStop?.invoke()
                } finally {
                    previous?.release()
                }
            }
            if (previous != null) store.runtimeChanged(componentId)
        }
        try {
            current.pause()
        } catch (error: Exception) {
            HollowEngine.LOGGER.error("Error while pausing node script '$canonicalPath'", error)
        } finally {
            if (!retain) current.destroy()
            if (key != null) coordinator.lifecycle.stop(key, current.job, current.stopCompletion)
            else current.job.cancel()
        }
    }

    private fun persistSafely(handle: RunningNodeHandle, phase: String): CompoundTag? = runCatching {
        handle.persist().copy()
    }.onFailure {
        HollowEngine.LOGGER.error("Error while $phase node script '$canonicalPath'", it)
    }.getOrNull()

    private fun lifecycleKey(): String? =
        canonicalPath.takeIf(String::isNotBlank)?.let { SceneNodeScriptRuntime.lifecycleKey(owner, it) }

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
        const val SCRIPT_PATH_KEY = "__script"
        val INACTIVE_SCOPE: CoroutineScope = CoroutineScope(Job().apply { cancel() })
    }
}
