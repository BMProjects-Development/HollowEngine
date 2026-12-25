package ru.hollowhorizon.hollowengine.common.scripting.nodes

import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.serialization.json.JsonObject
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.MinecraftServer
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObject
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.attachments.editor.ScriptEditorInfo
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scripting.compiling.CompiledScript
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptRegistry

/** Attaches registered node types to a scene or one of its objects. */
object NodeScriptRuntime {
    /**
     * Attaches the node [path] to [entity]'s root scene object.
     *
     * @param tag the data its `onLoad` handlers receive.
     * @param entry what to start with, see [ru.hollowhorizon.hollowengine.common.scripting.ScriptStartedEvent.entry].
     */
    fun attach(entity: Entity, path: String, tag: CompoundTag? = null, entry: String? = null): Boolean =
        attach(entity.sceneObject, path, tag, entry)

    fun attach(owner: ComponentOwner, path: String, tag: CompoundTag? = null, entry: String? = null): Boolean {
        if (owner.isRemoved || owner.scene.isClosed || !owner.scene.context.runsScripts || owner.scene.context.side != LogicalSide.SERVER) return false
        val canonicalPath = canonicalNodePath(path)
        if (hasScript(owner, canonicalPath) && NodeTypes.lookup(canonicalPath)?.rules?.allowMultiple != true) return false

        return attachComponent(owner, canonicalPath, nodeSave(tag), entry, compiled = null, discardOnFailure = false)
    }

    /**
     * Starts or restarts [path] on [owner] with saved [saved] payload.
     * Detaches any previous instance for [path] on [owner] so asynchronous `onStop` cleanup completes before launch.
     */
    internal fun start(
        owner: ComponentOwner,
        path: String,
        saved: CompoundTag,
        entry: String? = null,
        compiled: CompiledScript? = null,
        discardOnFailure: Boolean = owner is Scene,
    ): Boolean {
        if (owner.isRemoved || owner.scene.isClosed || !owner.scene.context.runsScripts || owner.scene.context.side != LogicalSide.SERVER) return false
        val canonicalPath = canonicalNodePath(path)
        detach(owner, canonicalPath)
        return attachComponent(owner, canonicalPath, saved.copy(), entry, compiled, discardOnFailure)
    }

    private fun attachComponent(
        owner: ComponentOwner,
        canonicalPath: String,
        saved: CompoundTag,
        entry: String?,
        compiled: CompiledScript?,
        discardOnFailure: Boolean,
    ): Boolean {
        if (owner.scene.extensionOrNull<NodeScriptExecutor>() == null) {
            val script = ScriptRegistry.parse(canonicalPath)
            return runCatching {
                val factory = NodeTypes.resolve(script, compiled)
                val id = UUID.randomUUID()
                if (factory == null || !factory.runsOn(owner.scene.context.side)) {
                    val key = NodeTypes.key(script)
                    if (NodeTypes.clientVersion(key) == null) return false
                    return SceneComponentData.setClientNode(owner, id, key, CompoundTag(), true)
                }
                val type = checkNotNull(NodeTypes.lookup(canonicalPath))
                if (!owner.canOfferInEditor(type)) return false
                val instance = factory.instantiate(owner, id, saved, entry)
                owner.attach(instance, id)
                true
            }.onFailure { HollowEngine.LOGGER.error("Cannot attach node '{}'", canonicalPath, it) }.getOrDefault(false)
        }
        val runtime = owner.addComponent<NodeScriptComponent> {
            path = canonicalPath
            if (this is ServerNodeScriptRuntime) setInitialLaunch(saved, entry, compiled, discardOnFailure)
        }
        if (runtime !is ServerNodeScriptRuntime || runtime.lastStartSucceeded) return true
        if (owner.component(runtime.componentId) === runtime) owner.detach(runtime.componentId)
        return false
    }

    fun attachLocal(owner: ComponentOwner, path: String, id: UUID = UUID.randomUUID()): UUID {
        val type = requireNotNull(NodeTypes.lookup(path)) { "Unregistered local node '$path'" }
        require(owner.component(id) == null && owner.canOfferInEditor(type) && owner.scene.canRun(type, local = true))
        return owner.attachLocal(type.create(owner, id), id)
    }

    private fun pathOf(value: Any): String? = when (value) {
        is NodeScript -> value.path
        is NodeScriptComponent -> value.path.takeIf(String::isNotBlank)?.let(::canonicalNodePath)
        is ComponentConfig -> (value.type.factory as? NodeFactory)?.path
        is ClientNodeBinding -> value.path
        else -> null
    }

    fun detach(entity: Entity, path: String): Boolean = entity.sceneObjectOrNull?.let { detach(it, path) } ?: false

    fun detach(owner: ComponentOwner, path: String): Boolean {
        val canonicalPath = canonicalNodePath(path)
        val matchingIds = owner.components.entries.mapNotNull { (id, value) ->
            id.takeIf { pathOf(value) == canonicalPath }
        }
        if (matchingIds.isEmpty()) return false
        var removed = false
        for (id in matchingIds) {
            if (owner.detach(id)) removed = true
        }
        return removed
    }

    fun detachAll(owner: ComponentOwner) {
        val ids = owner.components.entries.mapNotNull { (id, value) ->
            id.takeIf { pathOf(value) != null }
        }
        for (id in ids) {
            owner.detach(id)
        }
    }

    fun paths(entity: Entity): Set<String> = entity.sceneObjectOrNull?.let(::paths).orEmpty()

    fun paths(owner: ComponentOwner): Set<String> = owner.components.values.mapNotNullTo(linkedSetOf(), ::pathOf)

    internal fun contains(owner: ComponentOwner, path: String): Boolean {
        val canonicalPath = canonicalNodePath(path)
        if (hasScript(owner, canonicalPath)) return true
        return isStarting(owner, canonicalPath)
    }

    internal fun isStarting(owner: ComponentOwner, path: String): Boolean {
        val canonicalPath = canonicalNodePath(path)
        return owner.scene.extensionOrNull<SceneScriptCoordinator>()?.lifecycle?.isPending(NodeKey(owner, canonicalPath)) == true
    }

    internal fun isStopping(owner: ComponentOwner, path: String): Boolean {
        val canonicalPath = canonicalNodePath(path)
        return owner.scene.extensionOrNull<SceneScriptCoordinator>()?.lifecycle?.isStopping(NodeKey(owner, canonicalPath)) == true
    }

    internal fun executionPaths(owner: ComponentOwner): Set<String> = buildSet {
        addAll(paths(owner))
        owner.scene.extensionOrNull<SceneScriptCoordinator>()?.let { coordinator ->
            for (key in coordinator.lifecycle.pendingPaths()) if (key.owner === owner) add(key.path)
            for (key in coordinator.lifecycle.stoppingPaths()) if (key.owner === owner) add(key.path)
        }
    }

    internal fun onExecutionChanged(scene: Scene, listener: () -> Unit) {
        scene.scriptCoordinator.onExecutionChanged(listener)
    }

    fun editors(entity: Entity): List<ScriptEditorInfo> = entity.sceneObjectOrNull?.let(::editors).orEmpty()

    fun editors(owner: ComponentOwner): List<ScriptEditorInfo> = owner.components.values.mapNotNull { value ->
        when (value) {
            is NodeScript -> value.editor.describe(value.path)
            is ServerNodeScriptRuntime -> value.describeEditor()
            else -> null
        }
    }.sortedBy(ScriptEditorInfo::path)

    fun applyEditorValues(entity: Entity, path: String, values: JsonObject): Boolean =
        entity.sceneObjectOrNull?.let { applyEditorValues(it, path, values) } ?: false

    fun applyEditorValues(owner: ComponentOwner, path: String, values: JsonObject): Boolean {
        val canonicalPath = canonicalNodePath(path)
        owner.components.values.filterIsInstance<NodeScript>().singleOrNull { it.path == canonicalPath }?.let { script ->
            return runCatching {
                if (script.editor.apply(values)) NodeReplacement.replace(script, checkNotNull(NodeTypes.lookup(canonicalPath)))
                true
            }.getOrDefault(false)
        }
        val runtime = owner.components.values.firstNotNullOfOrNull { value ->
            if (value is ServerNodeScriptRuntime && value.path.isNotBlank() && canonicalNodePath(value.path) == canonicalPath) {
                value
            } else null
        } ?: return false
        return runtime.applyEditorValues(values)
    }

    fun activatePending(entity: Entity) {
        entity.sceneObjectOrNull?.scene?.let(::activatePending)
    }

    fun activatePending(scene: Scene) {
        val coordinator = scene.extensionOrNull<SceneScriptCoordinator>() ?: return
        coordinator.forEach { it.activatePending() }
        coordinator.scripts.toList().forEach { it.binding.activation?.ready(it) }
    }

    /** Stops every attached node of [namespace] across all active scenes, keeping their state. */
    fun suspendNamespace(namespace: String) = forEachRuntime { it.suspendNamespace(namespace) }

    /** Starts them again once the namespace is back. */
    fun resumeNamespace(namespace: String) = forEachRuntime { it.resumeNamespace(namespace) }

    internal fun reloadChanged(server: MinecraftServer, plan: NodeReloadPlan) =
        forEachRuntime { if (it.belongsToServer(server)) it.reloadChanged(plan) }

    private fun forEachRuntime(action: (ServerNodeScriptRuntime) -> Unit) {
        for (scene in Scene.liveScenes(LogicalSide.SERVER)) {
            scene.extensionOrNull<SceneScriptCoordinator>()?.forEach(action)
        }
    }

    private fun hasScript(owner: ComponentOwner, canonicalPath: String): Boolean =
        owner.components.values.any { value ->
            pathOf(value) == canonicalPath
        }
}

internal data class NodeKey(val owner: ComponentOwner, val path: String, val instance: UUID? = null)

internal val Scene.scriptCoordinator: SceneScriptCoordinator
    get() = extension { SceneScriptCoordinator(this) }

/** The scene owns the scripts, including suspended instances awaiting a restart. */
internal class SceneScriptCoordinator(scene: Scene) {
    private val listeners = mutableListOf<() -> Unit>()
    val scripts = linkedSetOf<NodeScript>()
    val runtimes = linkedSetOf<ServerNodeScriptRuntime>()
    val lifecycle = NodeLifecycle<NodeKey>(::notifyChanged) {
        scene.nodeScope() ?: inactiveScope
    }

    fun forEach(action: (ServerNodeScriptRuntime) -> Unit) {
        for (runtime in runtimes.toList()) if (runtime in runtimes) action(runtime)
    }

    fun onExecutionChanged(listener: () -> Unit) {
        listeners += listener
    }

    fun notifyChanged() {
        for (listener in listeners.toList()) listener()
    }

    private companion object {
        val inactiveScope = CoroutineScope(Job().apply { cancel() })
    }
}
