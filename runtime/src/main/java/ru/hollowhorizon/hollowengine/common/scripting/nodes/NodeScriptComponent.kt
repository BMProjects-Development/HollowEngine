package ru.hollowhorizon.hollowengine.common.scripting.nodes

import java.util.*
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.serialization.SerialName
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
import ru.hollowhorizon.hollowengine.common.scripting.reload.ScriptSides
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptRegistry
import ru.hollowhorizon.hollowengine.common.ui.scene.UiCompatible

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
@RequiresExtension(ComponentOwner::class)
@Runtime(ServerNodeScriptRuntime::class, LogicalSide.SERVER)
@SerialName(NODE_SCRIPT_ID)
@EditorHidden
open class NodeScriptComponent(
    var path: String = "",
) : Component(), UiCompatible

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

internal val Scene.nodeExecutor: NodeScriptExecutor
    get() = extensionOrNull<NodeScriptExecutor>() ?: DefaultNodeScriptExecutor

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
        if (ScriptSides.isClientSide(scriptId)) return null
        val receivers = when (owner) {
            is Scene -> when (val target = NodeAttachTargets.of(scriptId)) {
                NodeAttachTargets.AttachTarget.None, NodeAttachTargets.AttachTarget.Unknown -> emptyList()
                is NodeAttachTargets.AttachTarget.Host -> {
                    val type = target.type
                    if (type != null && type.isInstance(owner)) {
                        listOf(owner)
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
                listOf(receiver)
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
    private val executor get() = scene.nodeExecutor
    private val coordinator get() = scene.scriptCoordinator

    internal var canonicalPath: String = ""
        private set

    private var savedState: CompoundTag = CompoundTag()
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

    internal var lastStartSucceeded = true
        private set

    internal fun setInitialLaunch(
        saved: CompoundTag,
        entry: String?,
        compiled: CompiledScript? = null,
        discardOnFailure: Boolean = false,
    ) {
        savedState = saved
        pendingEntry = entry
        pendingCompiled = compiled
        discardOnStartFailure = discardOnFailure
    }

    override fun onAwake() {
        canonicalPath = normalizePath(path)
        coordinator.runtimes += this
    }

    override fun onEnable() {
        activateCurrent(pendingCompiled)
    }

    override fun onChanged(paths: Set<SchemaPath>) {
        val nextPath = normalizePath(path)
        if (nextPath == canonicalPath) return

        stopRunning()
        pendingCompiled = null
        canonicalPath = nextPath
        savedState = CompoundTag()
        dormant = false
        coordinator.notifyChanged()
        if (isActive) activateCurrent(compiled = null)
    }

    override fun onDisable() {
        waitingForLevel = false
        stopRunning(retain = true)
        coordinator.notifyChanged()
    }

    override fun onDestroy() {
        stopRunning()
        coordinator.runtimes -= this
        coordinator.notifyChanged()
    }

    override fun onSave(tag: CompoundTag) {
        instance?.let { persistSafely(it, "saving") }?.let { savedState = it }
        val latest = savedState
        if (latest.allKeys.any { latest.get(it) !is CompoundTag || !latest.getCompound(it).isEmpty }) {
            for (key in latest.allKeys) latest.get(key)?.let { tag.put(key, it.copy()) }
        }
        val scriptPath = canonicalPath.ifBlank { normalizePath(path) }
        if (scriptPath.isNotBlank()) tag.putString(SCRIPT_PATH_KEY, scriptPath)
    }

    override fun onLoad(tag: CompoundTag) {
        val currentPath = canonicalPath.ifBlank { normalizePath(path) }
        val savedPath = tag.getString(SCRIPT_PATH_KEY)
        if (savedPath.isNotBlank() && currentPath.isNotBlank() && savedPath != currentPath) {
            HollowEngine.LOGGER.warn("Ignoring incompatible node script state for '{}' (saved '{}')", currentPath, savedPath)
            return
        }
        if (currentPath.isBlank() && savedPath.isNotBlank()) path = savedPath
        savedState = tag.copy().apply { remove(SCRIPT_PATH_KEY) }
    }

    internal fun activatePending() {
        if (!isActive || !waitingForLevel || isDestroyed || canonicalPath.isBlank()) return
        activateCurrent(pendingCompiled)
    }

    internal fun reloadChanged(plan: NodeReloadPlan) {
        if (isDestroyed || canonicalPath.isBlank()) return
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
        val current = instance
        if (current != null) {
            persistSafely(current, "saving")?.let { savedState = it }
            dormant = true
        } else if (isActive) {
            dormant = true
        }
        stopRunning()
        coordinator.notifyChanged()
    }

    internal fun resumeNamespace(namespace: String) {
        if (!dormant || !isActive || waitingForLevel || isDestroyed || canonicalPath.isBlank()) return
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
        if (canonicalPath.isBlank() || !isActive || isDestroyed) return false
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
        return scheduleStart(NodeKey(owner, canonicalPath)) {
            val retained = instance
            if (retained == null) startNow(savedState, entry, compiled, discardOnFailure)
            else resumeNow(retained)
        }
    }

    private fun resumeNow(current: RunningNodeHandle): Boolean {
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
        savedState = saved
        val key = NodeKey(owner, canonicalPath)
        var latest = saved
        stopHandle(key, current) {
            latest = persistSafely(current, "saving stopped node") ?: saved
        }
        val accepted = scheduleStart(key) {
            savedState = latest
            startNow(latest, entry = null, compiled = compiled, discardOnFailure = false)
        }
        coordinator.notifyChanged()
        return accepted
    }

    private fun scheduleStart(key: NodeKey, start: () -> Boolean): Boolean {
        lastStartSucceeded = true
        coordinator.lifecycle.start(key) {
            lastStartSucceeded = isActive && !isDestroyed && !owner.isRemoved && !scene.isClosed && start()
        }
        return lastStartSucceeded
    }

    private fun startNow(
        saved: CompoundTag,
        entry: String?,
        compiled: CompiledScript?,
        discardOnFailure: Boolean,
    ): Boolean {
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
                scene.defer {
                    if (!owner.isRemoved && !scene.isClosed && owner.component(componentId) === this) {
                        owner.detach(componentId)
                    }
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

    private fun stopRunning(retain: Boolean = false) {
        val key = lifecycleKey()
        val current = instance
        if (current != null) stopHandle(key, current, retain)
        else if (key != null) coordinator.lifecycle.cancelStart(key)
    }

    private fun stopHandle(
        key: NodeKey?, current: RunningNodeHandle, retain: Boolean = false, afterStop: (() -> Unit)? = null,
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
            if (current.job.isActive) current.pause()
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

    private fun lifecycleKey(): NodeKey? = canonicalPath.takeIf(String::isNotBlank)?.let { NodeKey(owner, it) }

    private fun defaultExpectedReceivers(owner: ComponentOwner, canonicalPath: String): Int {
        if (owner !is Scene) return 1
        val target = NodeAttachTargets.of(ScriptRegistry.parse(canonicalPath))
        return if (target is NodeAttachTargets.AttachTarget.Host) 1 else 0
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
    }
}
