package ru.hollowhorizon.hollowengine.common.scripting.nodes

import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import net.minecraft.nbt.CompoundTag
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

    fun attach(owner: ComponentOwner, path: String, tag: CompoundTag? = null, entry: String? = null): Boolean =
        attachComponent(owner, path, tag, entry, restart = false)

    /** Explicit restarts wait for the previous activation's stop handlers before launching the new one. */
    internal fun start(
        owner: ComponentOwner,
        path: String,
        tag: CompoundTag? = null,
        entry: String? = null,
        compiled: CompiledScript? = null,
    ): Boolean = attachComponent(owner, path, tag, entry, restart = true, compiled = compiled)

    private fun attachComponent(
        owner: ComponentOwner,
        path: String,
        tag: CompoundTag?,
        entry: String?,
        restart: Boolean,
        compiled: CompiledScript? = null,
    ): Boolean {
        val scene = owner.scene
        if (owner.isRemoved || scene.isClosed || !scene.context.runsScripts || scene.context.side != LogicalSide.SERVER) return false
        val script = ScriptRegistry.parse(path)
        val canonicalPath = ScriptRegistry.display(script)
        return runCatching {
            val key = NodeTypes.key(script)
            val registered = ComponentRegistry.ofOrNull(key)
            val known = registered != null || NodeTypes.clientPath(key) != null
            when {
                compiled != null -> NodeTypes.publish(script, compiled.fingerprint) { compiled }
                (restart || !known) && ScriptRegistry.artifacts(script) != null -> NodeTypes.prepare(script)
            }
            val type = ComponentRegistry.ofOrNull(key)
            val previous = owner.components.filterValues { pathOf(it) == canonicalPath }.keys
            if (!restart && previous.isNotEmpty() && type?.rules?.allowMultiple != true) return false
            val id = UUID.randomUUID()
            if (NodeTypes.clientVersion(key) != null) {
                if (restart) return false
                return SceneComponentData.setClientNode(owner, id, key, CompoundTag(), true)
            }
            val factory = type?.factory as? NodeFactory ?: return false
            if (!factory.runsOn(scene.context.side) || !type.rules.acceptsOwner(owner)) return false
            if (ComponentHierarchy.attachmentProblem(owner, factory.type, previous.singleOrNull()) != null) return false
            val saved = tag?.let { CompoundTag().apply { put(EXTRAS, it.copy()) } }
            val instance = factory.instantiate(owner, id, saved, entry)
            try {
                if (restart) previous.forEach { owner.detach(it) }
                owner.attach(instance, id)
                true
            } catch (failure: Throwable) {
                if (owner.component(id) === instance) owner.detach(id) else instance.binding.scope.cancel()
                throw failure
            }
        }.onFailure { HollowEngine.LOGGER.error("Cannot attach node '{}'", canonicalPath, it) }.getOrDefault(false)
    }

    /** Editable prefab data without executing the script constructor. */
    fun configuration(path: String): ComponentConfig {
        val type = requireNotNull(NodeTypes.lookup(path)) { "Unregistered local node '$path'" }
        require(type.factory is NodeFactory)
        return ComponentConfig(type)
    }

    fun attachLocal(owner: ComponentOwner, path: String, id: UUID = UUID.randomUUID()): UUID {
        val type = requireNotNull(NodeTypes.lookup(path)) { "Unregistered local node '$path'" }
        require(owner.component(id) == null && owner.canOfferInEditor(type) && owner.scene.canRun(type, local = true))
        return owner.attachLocal(type.create(owner, id), id)
    }

    private fun pathOf(value: Any): String? = when (value) {
        is NodeScript -> value.path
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
        if (owner.components.values.any { pathOf(it) == canonicalPath }) return true
        return isStarting(owner, canonicalPath)
    }

    internal fun isStarting(owner: ComponentOwner, path: String): Boolean {
        val canonicalPath = canonicalNodePath(path)
        return owner.scene.extensionOrNull<SceneScriptCoordinator>()?.lifecycle?.pendingPaths()
            ?.any { it.owner === owner && it.path == canonicalPath } == true
    }

    internal fun isStopping(owner: ComponentOwner, path: String): Boolean {
        val canonicalPath = canonicalNodePath(path)
        return owner.scene.extensionOrNull<SceneScriptCoordinator>()?.lifecycle?.stoppingPaths()
            ?.any { it.owner === owner && it.path == canonicalPath } == true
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
        (value as? NodeScript)?.editor?.describe(value.path)
    }.sortedBy(ScriptEditorInfo::path)

    fun applyEditorValues(entity: Entity, path: String, values: JsonObject): Boolean =
        entity.sceneObjectOrNull?.let { applyEditorValues(it, path, values) } ?: false

    fun applyEditorValues(owner: ComponentOwner, path: String, values: JsonObject): Boolean {
        val canonicalPath = canonicalNodePath(path)
        val script = owner.components.values.filterIsInstance<NodeScript>().singleOrNull { it.path == canonicalPath } ?: return false
        return runCatching {
            if (script.editor.apply(values)) NodeReplacement.replace(script, checkNotNull(NodeTypes.lookup(canonicalPath)))
            true
        }.onFailure { HollowEngine.LOGGER.error("Cannot update node '{}'", canonicalPath, it) }.getOrDefault(false)
    }

    /** Called by a scene host after publishing its live state. */
    fun activatePending(scene: Scene) {
        val coordinator = scene.extensionOrNull<SceneScriptCoordinator>() ?: return
        coordinator.scripts.toList().forEach { it.activation.ready() }
    }

    /** Resource reload resumes matching instances after their types have been published again. */
    internal fun suspendNamespace(namespace: String) {
        for (side in LogicalSide.entries) for (scene in Scene.liveScenes(side)) {
            if (!scene.context.runsScripts) continue
            scene.nodeScope()?.launch {
                if (scene.isClosed) return@launch
                val coordinator = scene.extensionOrNull<SceneScriptCoordinator>() ?: return@launch
                for (script in coordinator.scripts.toList()) {
                    if (!script.isDestroyed && ScriptRegistry.parse(script.path).namespace == namespace)
                        script.activation.suspendInstance()
                }
            }
        }
    }
}

internal data class NodeKey(val owner: ComponentOwner, val path: String, val instance: UUID? = null)

internal val Scene.scriptCoordinator: SceneScriptCoordinator
    get() = extension { SceneScriptCoordinator(this) }

/** The scene owns the scripts, including suspended instances awaiting a restart. */
internal class SceneScriptCoordinator(scene: Scene) {
    private val listeners = mutableListOf<() -> Unit>()
    val scripts = linkedSetOf<NodeScript>()
    val lifecycle = NodeLifecycle<NodeKey>(::notifyChanged) {
        scene.nodeScope() ?: inactiveScope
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
