package ru.hollowhorizon.hollowengine.common.scripting.nodes

import kotlinx.serialization.json.JsonObject
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.MinecraftServer
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObject
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.attachments.editor.ScriptEditorInfo
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.ComponentOwner
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.componentLifecycle
import ru.hollowhorizon.hollowengine.common.scripting.compiling.CompiledScript
import java.util.UUID

/**
 * Facade for attaching, starting, stopping, and inspecting `*.node.kts` [NodeScriptComponent] scripts
 * on any server [ComponentOwner] ([Scene] or [ru.hollowhorizon.hollowengine.common.scene.SceneObject]).
 */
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
        if (owner.isRemoved || owner.scene.isClosed || owner.scene.context.side != LogicalSide.SERVER) return false
        val canonicalPath = canonicalNodePath(path)
        if (hasScript(owner, canonicalPath)) return false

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
        if (owner.isRemoved || owner.scene.isClosed || owner.scene.context.side != LogicalSide.SERVER) return false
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
        val id = UUID.randomUUID()
        owner.attach(NodeScriptComponent(canonicalPath, saved), id, enabled = false, persistent = true)
        val runtime = owner.componentLifecycle(id) as? ServerNodeScriptRuntime
        runtime?.setInitialLaunch(entry, compiled, discardOnFailure)
        owner.setComponentEnabled(id, true)
        if (runtime != null && !runtime.lastStartSucceeded) {
            if (owner.component(id) != null) owner.detach(id)
            return false
        }
        return true
    }

    fun detach(entity: Entity, path: String): Boolean =
        entity.sceneObjectOrNull?.let { detach(it, path) } ?: false

    fun detach(owner: ComponentOwner, path: String): Boolean {
        val canonicalPath = canonicalNodePath(path)
        val matchingIds = owner.components.entries.mapNotNull { (id, value) ->
            id.takeIf {
                value is NodeScriptComponent && value.path.isNotBlank() && canonicalNodePath(value.path) == canonicalPath
            }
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
            id.takeIf { value is NodeScriptComponent }
        }
        for (id in ids) {
            owner.detach(id)
        }
    }

    fun paths(entity: Entity): Set<String> =
        entity.sceneObjectOrNull?.let(::paths).orEmpty()

    fun paths(owner: ComponentOwner): Set<String> = buildSet {
        for (value in owner.components.values) {
            val component = value as? NodeScriptComponent ?: continue
            if (component.path.isNotBlank()) add(canonicalNodePath(component.path))
        }
    }

    internal fun contains(owner: ComponentOwner, path: String): Boolean {
        val canonicalPath = canonicalNodePath(path)
        if (hasScript(owner, canonicalPath)) return true
        return isStarting(owner, canonicalPath)
    }

    internal fun isStarting(owner: ComponentOwner, path: String): Boolean {
        val canonicalPath = canonicalNodePath(path)
        return SceneNodeScriptRuntime.coordinatorOrNull(owner.scene)?.isPending(owner, canonicalPath) == true
    }

    internal fun isStopping(owner: ComponentOwner, path: String): Boolean {
        val canonicalPath = canonicalNodePath(path)
        return SceneNodeScriptRuntime.coordinatorOrNull(owner.scene)?.isStopping(owner, canonicalPath) == true
    }

    internal fun executionPaths(owner: ComponentOwner): Set<String> = buildSet {
        addAll(paths(owner))
        SceneNodeScriptRuntime.coordinatorOrNull(owner.scene)?.let { coordinator ->
            addAll(coordinator.pendingPaths(owner))
            addAll(coordinator.stoppingPaths(owner))
        }
    }

    internal fun onExecutionChanged(scene: Scene, listener: () -> Unit) {
        SceneNodeScriptRuntime.onExecutionChanged(scene, listener)
    }

    fun editors(entity: Entity): List<ScriptEditorInfo> =
        entity.sceneObjectOrNull?.let(::editors).orEmpty()

    fun editors(owner: ComponentOwner): List<ScriptEditorInfo> =
        owner.components.entries.mapNotNull { (id, value) ->
            if (value !is NodeScriptComponent) return@mapNotNull null
            (owner.componentLifecycle(id) as? ServerNodeScriptRuntime)?.describeEditor()
        }.sortedBy(ScriptEditorInfo::path)

    fun applyEditorValues(entity: Entity, path: String, values: JsonObject): Boolean =
        entity.sceneObjectOrNull?.let { applyEditorValues(it, path, values) } ?: false

    fun applyEditorValues(owner: ComponentOwner, path: String, values: JsonObject): Boolean {
        val canonicalPath = canonicalNodePath(path)
        val runtime = owner.components.entries.firstNotNullOfOrNull { (id, value) ->
            if (value is NodeScriptComponent && value.path.isNotBlank() && canonicalNodePath(value.path) == canonicalPath) {
                owner.componentLifecycle(id) as? ServerNodeScriptRuntime
            } else null
        } ?: return false
        return runtime.applyEditorValues(values)
    }

    fun activatePending(entity: Entity) = SceneNodeScriptRuntime.activatePending(entity)

    fun activatePending(scene: Scene) = SceneNodeScriptRuntime.activatePending(scene)

    /** Stops every attached node of [namespace] across all active scenes, keeping their state. */
    fun suspendNamespace(namespace: String) = SceneNodeScriptRuntime.suspendNamespace(namespace)

    /** Starts them again once the namespace is back. */
    fun resumeNamespace(namespace: String) = SceneNodeScriptRuntime.resumeNamespace(namespace)

    internal fun reloadChanged(server: MinecraftServer, plan: NodeReloadPlan) =
        SceneNodeScriptRuntime.reloadChanged(server, plan)

    private fun hasScript(owner: ComponentOwner, canonicalPath: String): Boolean =
        owner.components.values.any { value ->
            value is NodeScriptComponent && value.path.isNotBlank() && canonicalNodePath(value.path) == canonicalPath
        }
}
