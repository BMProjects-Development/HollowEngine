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
import ru.hollowhorizon.hollowengine.common.scripting.ScriptContext
import ru.hollowhorizon.hollowengine.common.scripting.compiling.CompiledScript
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptId
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptRegistry

/** Attaches registered node types to a scene or one of its objects. */
object NodeScriptRuntime {
    /**
     * Attaches the node [path] to [entity]'s root scene object, resolving unqualified paths in [scriptContext].
     *
     * @param tag the data its `onLoad` handlers receive.
     * @param entry what to start with, see [ru.hollowhorizon.hollowengine.common.scripting.ScriptStartedEvent.entry].
     */
    context(scriptContext: ScriptContext)
    fun attach(entity: Entity, path: String, tag: CompoundTag? = null, entry: String? = null): Boolean =
        attach(entity, scriptContext.resolve(path), tag, entry)

    fun attach(entity: Entity, script: ScriptId, tag: CompoundTag? = null, entry: String? = null): Boolean =
        attach(entity.sceneObject, script, tag, entry)

    context(scriptContext: ScriptContext)
    fun attach(owner: ComponentOwner, path: String, tag: CompoundTag? = null, entry: String? = null): Boolean =
        attach(owner, scriptContext.resolve(path), tag, entry)

    fun attach(owner: ComponentOwner, script: ScriptId, tag: CompoundTag? = null, entry: String? = null): Boolean =
        attachComponent(owner, script, tag, entry, restart = false)

    /** Explicit restarts wait for the previous activation's stop handlers before launching the new one. */
    internal fun start(
        owner: ComponentOwner,
        script: ScriptId,
        tag: CompoundTag? = null,
        entry: String? = null,
        compiled: CompiledScript? = null,
    ): Boolean = attachComponent(owner, script, tag, entry, restart = true, compiled = compiled)

    private fun attachComponent(
        owner: ComponentOwner,
        script: ScriptId,
        tag: CompoundTag?,
        entry: String?,
        restart: Boolean,
        compiled: CompiledScript? = null,
    ): Boolean {
        val scene = owner.scene
        if (owner.isRemoved || scene.isClosed || !scene.context.runsScripts || scene.context.side != LogicalSide.SERVER) return false
        val canonicalPath = ScriptRegistry.display(script)
        return runCatching {
            val key = NodeTypes.key(script)
            val registered = ComponentRegistry.ofOrNull(key)
            val known = registered != null || NodeTypes.clientScript(key) != null
            when {
                compiled != null -> NodeTypes.publish(script, compiled.fingerprint) { compiled }
                (restart || !known) && ScriptRegistry.artifacts(script) != null -> NodeTypes.prepare(script)
            }
            val type = ComponentRegistry.ofOrNull(key)
            val previous = owner.components.filterValues { scriptIdOf(it) == script }.keys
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
    context(scriptContext: ScriptContext)
    fun configuration(path: String): ComponentConfig = configuration(scriptContext.resolve(path))

    fun configuration(script: ScriptId): ComponentConfig {
        val type = requireNotNull(NodeTypes.lookup(script)) { "Unregistered local node '${ScriptRegistry.display(script)}'" }
        require(type.factory is NodeFactory)
        return ComponentConfig(type)
    }

    context(scriptContext: ScriptContext)
    fun attachLocal(owner: ComponentOwner, path: String, id: UUID = UUID.randomUUID()): UUID =
        attachLocal(owner, scriptContext.resolve(path), id)

    fun attachLocal(owner: ComponentOwner, script: ScriptId, id: UUID = UUID.randomUUID()): UUID {
        val type = requireNotNull(NodeTypes.lookup(script)) { "Unregistered local node '${ScriptRegistry.display(script)}'" }
        require(owner.component(id) == null && owner.canOfferInEditor(type) && owner.scene.canRun(type, local = true))
        return owner.attachLocal(type.create(owner, id), id)
    }

    private fun scriptIdOf(value: Any): ScriptId? = when (value) {
        is NodeScript -> value.scriptId
        is ComponentConfig -> (value.type.factory as? NodeFactory)?.script
        is ClientNodeBinding -> value.scriptId
        else -> null
    }

    private fun pathOf(value: Any): String? = when (value) {
        is NodeScript -> value.path
        is ComponentConfig -> (value.type.factory as? NodeFactory)?.path
        is ClientNodeBinding -> ScriptRegistry.display(value.scriptId)
        else -> null
    }

    context(scriptContext: ScriptContext)
    fun detach(entity: Entity, path: String): Boolean = detach(entity, scriptContext.resolve(path))

    fun detach(entity: Entity, script: ScriptId): Boolean = entity.sceneObjectOrNull?.let { detach(it, script) } ?: false

    context(scriptContext: ScriptContext)
    fun detach(owner: ComponentOwner, path: String): Boolean = detach(owner, scriptContext.resolve(path))

    fun detach(owner: ComponentOwner, script: ScriptId): Boolean {
        val matchingIds = owner.components.entries.mapNotNull { (id, value) ->
            id.takeIf { scriptIdOf(value) == script }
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

    internal fun contains(owner: ComponentOwner, script: ScriptId): Boolean {
        if (owner.components.values.any { scriptIdOf(it) == script }) return true
        return isStarting(owner, script)
    }

    internal fun contains(owner: ComponentOwner, path: String): Boolean =
        contains(owner, ScriptRegistry.parse(path))

    internal fun isStarting(owner: ComponentOwner, script: ScriptId): Boolean {
        val canonicalPath = ScriptRegistry.display(script)
        return owner.scene.extensionOrNull<SceneScriptCoordinator>()?.lifecycle?.pendingPaths()
            ?.any { it.owner === owner && it.path == canonicalPath } == true
    }

    internal fun isStarting(owner: ComponentOwner, path: String): Boolean =
        isStarting(owner, ScriptRegistry.parse(path))

    internal fun isStopping(owner: ComponentOwner, script: ScriptId): Boolean {
        val canonicalPath = ScriptRegistry.display(script)
        return owner.scene.extensionOrNull<SceneScriptCoordinator>()?.lifecycle?.stoppingPaths()
            ?.any { it.owner === owner && it.path == canonicalPath } == true
    }

    internal fun isStopping(owner: ComponentOwner, path: String): Boolean =
        isStopping(owner, ScriptRegistry.parse(path))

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
        val target = ScriptRegistry.parse(path)
        val canonicalPath = ScriptRegistry.display(target)
        val script = owner.components.values.filterIsInstance<NodeScript>().singleOrNull { it.scriptId == target } ?: return false
        return runCatching {
            if (script.editor.apply(values)) NodeReplacement.replace(script, checkNotNull(NodeTypes.lookup(target)))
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
                    if (!script.isDestroyed && script.scriptId.namespace == namespace)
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
