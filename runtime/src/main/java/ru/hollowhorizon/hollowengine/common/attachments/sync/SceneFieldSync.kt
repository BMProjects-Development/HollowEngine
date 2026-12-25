@file:UseSerializers(ForUuid::class, ForCompoundNBT::class)

package ru.hollowhorizon.hollowengine.common.attachments.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.api.schema.schema
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngineOrNull
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NODE_SCRIPT_ID
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeReplicas
import ru.hollowhorizon.hollowengine.common.scripting.nodes.ServerNodeScriptRuntime
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForCompoundNBT
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import ru.hollowhorizon.hollowengine.common.ui.scene.SceneWidgetInput
import java.util.UUID

@Serializable
data class SceneFieldDelta(
    val target: SceneAddress,
    val id: UUID,
    val type: String,
    val fields: CompoundTag,
    val version: String? = null,
)

/** A structural update lists nodes in parent-first order. Null nodes means a field-only batch. */
@Serializable
data class SceneNodeSync(
    val path: List<String>,
    val imported: Boolean = false,
    val source: String? = null,
    val overrideSource: Boolean = false,
    val pose: CompoundTag? = null,
    val enabled: Boolean? = null,
    val components: CompoundTag = CompoundTag(),
    val removed: List<UUID> = emptyList(),
    val click: UUID? = null,
)

@Serializable
data class SceneSyncUpdate(
    val nodes: List<SceneNodeSync>? = null,
    val fields: List<SceneFieldDelta> = emptyList(),
    val sceneComponents: CompoundTag = CompoundTag(),
    val removedSceneComponents: List<UUID> = emptyList(),
    val primary: String? = null,
) {
    internal fun applyTo(scene: Scene) {
        if (nodes != null) {
            val branches = nodes.groupBy { it.path.first() }
            require(primary == null || primary in branches) { "Unknown model binding '$primary'" }
            scene.extensionOrNull<ScriptFields>()?.values?.clear()
            scene.loadComponents {
                for (root in scene.children.toList()) if (root.name !in branches) root.remove()
                for ((name, records) in branches) {
                    val root = scene.children.find { it.name == name } ?: scene.create(name)
                    reconcile(root, records)
                }
                SceneComponentData.apply(scene, sceneComponents, true, removedSceneComponents.toSet())
            }
        }
        applyFields(scene)
    }

    internal fun applyTo(root: SceneObject) {
        if (nodes != null) {
            root.scene.extensionOrNull<ScriptFields>()?.values?.clear()
            root.scene.loadComponents {
                reconcile(root, nodes)
                SceneComponentData.apply(root.scene, sceneComponents, true, removedSceneComponents.toSet())
            }
        }
        applyFields(root.scene, root)
    }

    private fun reconcile(root: SceneObject, incoming: List<SceneNodeSync>) {
        val records = incoming.associateBy { it.path }
        val rootPath = incoming.firstOrNull()?.path ?: listOf(root.name)
        require(rootPath.size == 1 && records.size == incoming.size)
        if (root.name != rootPath.single()) root.rename(rootPath.single())
        val children = incoming.drop(1).groupBy { it.path.dropLast(1) }
        fun visit(node: SceneObject, path: List<String>) {
            val state = records[path]
            if (!node.isSynthetic) {
                if (node.isImported && state?.overrideSource != true) node.resetSceneSourceOverride()
                else node.setSceneSourceState(state?.source?.let(::SceneSource), state?.overrideSource)
            }
            SceneConstraintSolver.restore(node)
            node.localTransform.set(state?.pose?.let(SceneTransformSerializer::readPose) ?: node.baseTransform())
            node.enabled = state?.enabled ?: node.defaultEnabled
            node.scene.extensionOrNull<SceneProjection>()?.received(node)
            node.unresolvedOps = null
            if (node.sceneSource != null && !node.sourceReady) node.mountSceneSource()
            SceneComponentData.apply(node, state?.components ?: CompoundTag(), true, state?.removed.orEmpty().toSet())
            if (state?.click != null) node.scene.extension(::SceneWidgetInput).receive(node, state.click)
            else node.scene.extensionOrNull<SceneWidgetInput>()?.receive(node, null)
            val branch = children[path].orEmpty()
            val names = branch.mapNotNullTo(linkedSetOf()) { if (it.imported) null else it.path.last() }
            node.reconcileChildren(names) { child -> visit(child, path + child.name) }
            if (node.sceneSource != null && !node.sourceReady) {
                val pending = mutableListOf<PrefabOp>()
                fun defer(record: SceneNodeSync) {
                    record.deferInto(record.path.drop(path.size), pending)
                    children[record.path]?.forEach(::defer)
                }
                for (child in branch) if (child.imported && node.child(child.path.last()) == null) defer(child)
                if (pending.isNotEmpty()) {
                    node.unresolvedOps = pending
                    node.deferredSyncOnly = true
                }
            }
        }
        visit(root, rootPath)
    }

    private fun SceneNodeSync.deferInto(path: List<String>, out: MutableList<PrefabOp>) {
        if (!imported) out += PrefabOp.AddNode(path.dropLast(1), path.last(), pose, enabled ?: true, source)
        else {
            if (overrideSource) out += PrefabOp.SetSource(path, source)
            pose?.let { out += PrefabOp.SetPose(path, it) }
            enabled?.let { out += PrefabOp.SetEnabled(path, it) }
        }
        for (key in components.allKeys) out += PrefabOp.SetComponent(path, UUID.fromString(key), components.getCompound(key))
        for (id in removed) out += PrefabOp.RemoveComponent(path, id)
    }

    private fun mergePending(root: SceneObject, delta: SceneFieldDelta) {
        var mount = root
        for (name in delta.target.path.drop(1)) mount = mount.child(name) ?: break
        val path = delta.target.path.drop(mount.address.path.size)
        val pending = mount.unresolvedOps ?: return
        val op = pending.filterIsInstance<PrefabOp.SetComponent>().lastOrNull {
            it.id == delta.id && it.path == path && it.component.getString("type") == delta.type
        } ?: return
        val updated = op.component.copy()
        updated.getCompound("data").merge(delta.fields)
        mount.unresolvedOps = pending.map { if (it === op) op.copy(component = updated) else it }
    }

    private fun applyFields(scene: Scene, branch: SceneObject? = null) {
        for (delta in fields) {
            if (delta.target.isExternal) continue
            val root = if (delta.target.isScene) null else {
                val name = delta.target.path.firstOrNull() ?: continue
                if (branch != null && name != branch.name) continue
                scene.children.find { it.name == name } ?: continue
            }
            if (delta.type == NODE_SCRIPT_ID) {
                if (root == null) continue
                val values = scene.extension(::ScriptFields).values
                val target = values.getOrPut(delta.target to delta.id) { CompoundTag() }
                for (key in delta.fields.allKeys) target.put(key, delta.fields.get(key)!!.copy())
                continue
            }
            val node = if (root == null) scene else root.resolveEditTarget(delta.target)
            if (node == null) {
                if (root != null) mergePending(root, delta)
                continue
            }
            if (node.isLocal(delta.id)) continue
            delta.version?.let { scene.extensionOrNull<NodeReplicas>()?.update(node, delta.id, delta.type, it, delta.fields) }
            val component = node.component(delta.id) as? Component ?: continue
            val type = ComponentRegistry.typeOf(component) ?: continue
            if (type.id.toString() != delta.type || type.factory?.version != delta.version || !type.synced) continue
            component.schema().syncCodec.restore(component, delta.fields)
            node.componentSet.entry(delta.id)?.let {
                node.scene.extensionOrNull<SceneProjection>()?.received(it, delta.fields.allKeys)
            }
        }
    }
}

private class ScriptFields {
    val values = mutableMapOf<Pair<SceneAddress, UUID>, CompoundTag>()
}

/** Public fields of a server script. The script and its save sections stay on the server. */
fun SceneObject.syncedScriptFields(id: UUID): CompoundTag? =
    scene.extensionOrNull<ScriptFields>()?.values?.get(address to id)?.copy()

/** Confined to the owning server scene. Structural changes supersede pending field writes. */
internal class SceneFieldSync {
    private var structural = false
    private val dirty = linkedMapOf<SceneComponentRef<ComponentOwner>, MutableSet<String>>()
    val pending get() = structural || dirty.isNotEmpty()

    fun record(event: SceneChangedEvent): Boolean {
        val node = event.owner
        if (!event.replicate) {
            // Deltas read live values at flush time. A later local write supersedes a queued field.
            if (event !is SceneChangedEvent.Component || dirty.isEmpty()) return false
            val change = event.change as? ComponentChange.Properties ?: return false
            val ref = SceneComponentRef(node, event.id)
            val keys = dirty[ref] ?: return false
            for (path in change.paths) path.rootField?.let { keys.remove(it.key) }
            if (keys.isEmpty()) dirty.remove(ref)
            return false
        }
        if (event is SceneChangedEvent.Component) {
            val ref = SceneComponentRef(node, event.id)
            val change = event.change
            if (change is ComponentChange.Properties) {
                var selected = false
                for (path in change.paths) {
                    val field = path.rootField ?: continue
                    if (!field.synced) continue
                    selected = true
                    if (!structural) dirty.getOrPut(ref) { linkedSetOf() }.add(field.key)
                }
                return selected
            }
        }
        structural = true
        dirty.clear()
        return true
    }

    private fun encode(ref: SceneComponentRef<ComponentOwner>, keys: Set<String>?): SceneFieldDelta? {
        val owner = ref.owner
        if (owner.isRemoved) return null
        val value = owner.component(ref.id) ?: return null
        val component = if (value is ServerNodeScriptRuntime) value.component ?: return null
        else value as? Component ?: return null
        val type = ComponentRegistry.typeOf(value) ?: return null
        if (!type.synced && value !is ServerNodeScriptRuntime) return null
        val codec = component.schema().syncCodec
        if (codec.fields.isEmpty()) return null
        val source = owner.scene.extensionOrNull<SceneProjection>()?.let { projection ->
            owner.componentSet.entry(ref.id)?.let(projection::fields)
        }
        val data = codec.save(component, keys, source)
        return SceneFieldDelta(owner.ownerAddress, ref.id, type.id.toString(), data, type.factory?.version)
    }

    fun baseline(root: SceneObject) = baseline(root.scene, root, listOf(root))

    fun baseline(scene: Scene, primary: SceneObject? = null, roots: List<SceneObject> = scene.children): SceneSyncUpdate {
        val projection = scene.extensionOrNull<SceneProjection>()
        val input = scene.extensionOrNull<SceneWidgetInput>()
        val poses = scene.poseEngineOrNull?.restPoses().orEmpty()
        val nodes = linkedMapOf<List<String>, SceneNodeSync>()
        val fields = mutableListOf<SceneFieldDelta>()
        fun visit(node: SceneObject, path: List<String>) {
            val components = CompoundTag()
            for ((id, value) in node.components) {
                if (value is ServerNodeScriptRuntime) {
                    if (node.isLocal(id)) continue
                    encode(SceneComponentRef(node, id), null)?.let(fields::add)
                } else {
                    val tag = SceneComponentData.network(node, id, projection) ?: continue
                    components.put(id.toString(), tag)
                }
            }
            val before = nodes.size
            val fromScene = node in scene.prefabMount.imported
            val record = SceneNodeSync(
                path, node.isImported && !fromScene, node.sceneSource?.location, node.isSceneSourceOverridden,
                (poses[node] ?: SceneConstraintSolver.unconstrainedPose(node))
                    .takeUnless { it.hasSamePoseAs(if (fromScene) IDENTITY_TRANSFORM else node.baseTransform()) }?.let(SceneTransformSerializer::writePose),
                projection?.enabled(node) ?: node.enabled, components,
                node.removedDefaults.orEmpty().filter { id ->
                    node.createDefaultComponent(id)?.data?.let(SceneComponentData::synced) != false
                },
                click = input?.token(node),
            )
            nodes[path] = record
            for (child in node.children) visit(child, path + child.name)
            if (record.imported && record.click == null && nodes.size == before + 1 && components.isEmpty && record.removed.isEmpty() &&
                record.pose == null && record.enabled == node.defaultEnabled && !record.overrideSource && node.unresolvedOps.isNullOrEmpty()
            ) nodes.remove(path)
            for (op in node.unresolvedOps.orEmpty()) {
                val target = path + op.targetPath + (if (op is PrefabOp.AddNode) listOf(op.name) else emptyList())
                for (length in path.size + 1..target.size) {
                    val prefix = target.take(length)
                    nodes.getOrPut(prefix) { SceneNodeSync(prefix, imported = true) }
                }
                val record = nodes.getValue(target)
                nodes[target] = when (op) {
                    is PrefabOp.AddNode -> record.copy(imported = false, source = op.source, pose = op.pose, enabled = op.enabled)
                    is PrefabOp.SetSource -> record.copy(source = op.source, overrideSource = true)
                    is PrefabOp.SetEnabled -> record.copy(enabled = op.enabled)
                    is PrefabOp.SetPose -> record.copy(pose = op.pose)
                    is PrefabOp.RemoveComponent -> record.copy(removed = record.removed + op.id)
                    is PrefabOp.SetComponent -> {
                        SceneComponentData.forNetwork(op.component)?.let { record.components.put(op.id.toString(), it) }
                        record
                    }
                }
            }
        }
        for (root in roots) visit(root, listOf(root.name))
        val owner = scene
        val sceneComponents = CompoundTag()
        for (id in owner.components.keys) {
            SceneComponentData.network(owner, id, projection)?.let { sceneComponents.put(id.toString(), it) }
        }
        val removed = owner.removedDefaults.orEmpty().filter {
            owner.createDefaultComponent(it)?.data?.let(SceneComponentData::synced) != false
        }
        return SceneSyncUpdate(nodes.values.toList(), fields, sceneComponents, removed, primary?.name)
    }

    fun drain(root: SceneObject) = drain(root.scene, root, listOf(root))

    fun drain(scene: Scene, primary: SceneObject? = null, roots: List<SceneObject> = scene.children): SceneSyncUpdate? {
        if (!pending) return null
        val update = if (structural) baseline(scene, primary, roots) else SceneSyncUpdate(
            fields = dirty.mapNotNull { (ref, keys) -> encode(ref, keys) }
        )
        structural = false
        dirty.clear()
        return update
    }
}
