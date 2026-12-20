package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.HollowEngine
import java.util.*

private sealed interface TargetResolution {
    data class Found(val node: SceneObject, val pendingSource: Boolean) : TargetResolution
    data class Deferred(val mount: SceneObject, val mountPath: List<String>) : TargetResolution
    data object Missing : TargetResolution
}

internal object PrefabOverrides {
    fun captureOps(
        owner: SceneObject,
        projection: ComponentProjection = ComponentProjection.CONFIGURATION,
        includeScene: Boolean = false,
        projectScene: Boolean = false,
    ): List<PrefabOp> = buildList {
        val reload = projection == ComponentProjection.RELOAD
        val syncOnly = projection == ComponentProjection.NETWORK
        val transfer = projection == ComponentProjection.TRANSFER
        val rest = if (transfer) owner.scene.extensionOrNull<SceneProjection>() else null
        fun components(node: ComponentOwner, path: List<String>) {
            for (id in node.removedDefaults.orEmpty()) {
                if (!syncOnly || node.createDefaultComponent(id)?.data?.let(SceneComponentData::synced) != false)
                    add(PrefabOp.RemoveComponent(path, id, node is Scene))
            }
            for ((id, value) in node.components) {
                if (reload && value is Component && node.hasDefaultComponent(id)) continue
                val fromScene = projectScene && SceneComponentRef(node, id) in owner.scene.prefabMount.defaults
                if (!fromScene && projection != ComponentProjection.TRANSFER && node.isUnchangedDefault(id, value)) continue
                val entry = node.componentSet.entry(id) ?: continue
                if (rest?.includes(entry) == false) continue
                val encoded = if (syncOnly) SceneComponentData.network(node, id)
                    else SceneComponentData.encode(value, rest?.enabled(entry) ?: entry.enabled, projection, rest?.fields(entry))
                if (encoded != null) add(PrefabOp.SetComponent(path, id, encoded, node is Scene))
            }
        }
        fun capture(node: SceneObject, path: List<String>) {
            val isRoot = node === owner
            if (!node.isImported || projectScene && node in owner.scene.prefabMount.imported) {
                if (!isRoot) {
                    val poseTag = if (transfer || projectScene) SceneTransformSerializer.writePose(node.restPose())
                        else node.poseOverride()?.let(SceneTransformSerializer::writePose)
                    this += PrefabOp.AddNode(path.dropLast(1), node.name, poseTag, rest?.enabled(node) ?: node.enabled, node.sceneSource?.location)
                }
            } else if (!isRoot) {
                (if (transfer) node.restPose().takeUnless { it.hasSamePoseAs(node.baseTransform()) } else node.poseOverride())?.let {
                    this += PrefabOp.SetPose(path, SceneTransformSerializer.writePose(it))
                }
                val enabled = rest?.enabled(node) ?: node.enabled
                if (enabled != node.defaultEnabled) this += PrefabOp.SetEnabled(path, enabled)
                if (node.isSceneSourceOverridden) this += PrefabOp.SetSource(path, node.sceneSource?.location)
            }

            if (!isRoot || !reload) components(node, path)

            node.unresolvedOps?.forEach { deferred ->
                filterOpForSync(deferred, syncOnly)?.let { this += it.replacePathPrefix(emptyList(), path) }
            }
            if (!reload && !node.isImported && node.sceneSource != null && !node.sourceReady) {
                node.pendingSourceOps?.forEach { pending ->
                    filterOpForSync(pending, syncOnly)?.let { this += it.replacePathPrefix(emptyList(), path) }
                }
            }

            for (child in node.children) {
                if (isRoot && reload && !child.isImported) continue
                capture(child, path + child.name)
            }
        }
        if (includeScene) components(owner.requireSceneOwner(), emptyList())
        capture(owner, emptyList())
    }

    /** Reconcile an editor mirror or a transferred branch without recreating matching live instances. */
    fun replace(root: SceneObject, prefab: ScenePrefab, includeScene: Boolean = false) = root.scene.loadComponents {
        val byPath = prefab.ops.groupBy { it.targetPath }.toMutableMap()
        fun visit(node: SceneObject, path: List<String>, source: String?) {
            val changes = byPath.remove(path).orEmpty()
            node.unresolvedOps = null
            if (!node.isSynthetic) {
                val override = changes.filterIsInstance<PrefabOp.SetSource>().lastOrNull()
                when {
                    override != null -> node.setSceneSourceOverride(override.source?.let(::SceneSource))
                    node.isImported -> node.resetSceneSourceOverride()
                    else -> node.setSceneSource(source?.let(::SceneSource))
                }
                if (node.sceneSource != null && !node.sourceReady) node.mountSceneSource()
            }
            node.applyAuthoredPose(prefab.placements.poses[path] ?: node.baseTransform(), replicate = false)
            node.enabled = prefab.placements.switches[path] ?: node.defaultEnabled
            val data = CompoundTag()
            val removals = linkedSetOf<UUID>()
            val sceneData = CompoundTag()
            val sceneRemovals = linkedSetOf<UUID>()
            val children = linkedMapOf<String, PrefabOp.AddNode>()
            for (op in changes) when (op) {
                is PrefabOp.AddNode -> children[op.name] = op
                is PrefabOp.SetComponent -> {
                    if (node.placementOwner(op.component, op.isScene) is Scene) {
                        sceneRemovals.remove(op.id)
                        sceneData.put(op.id.toString(), op.component)
                    } else {
                        removals.remove(op.id)
                        data.put(op.id.toString(), op.component)
                    }
                }
                is PrefabOp.RemoveComponent -> {
                    if (op.isScene || node.bindingOwner(op.id) is Scene) {
                        sceneData.remove(op.id.toString())
                        sceneRemovals += op.id
                    } else {
                        data.remove(op.id.toString())
                        removals += op.id
                    }
                }
                else -> Unit
            }
            if (node === root && (includeScene || !sceneData.isEmpty || sceneRemovals.isNotEmpty())) {
                SceneComponentData.apply(node.requireSceneOwner(), sceneData, false, sceneRemovals)
            }
            SceneComponentData.apply(node, data, syncOnly = false, removals)
            val authored = children.keys.filterTo(linkedSetOf()) { name ->
                val child = node.child(name)
                child == null || !child.isImported || child !in root.scene.prefabMount.imported
            }
            node.reconcileChildren(authored) { child ->
                visit(child, path + child.name, children[child.name]?.source)
            }
        }
        visit(root, emptyList(), prefab.base)
        if (byPath.isNotEmpty()) {
            root.unresolvedOps = prefab.ops.filter { it.targetPath in byPath }
            applyDeferredOverrides(root, syncOnly = false)
        }
        if (!root.scene.context.preserveUnresolvedBindings && SceneBindingsLifecycle.areResourcesLoaded(root.scene.context.side)) {
            SceneBindingCleanup.cleanupBranch(root, log = true)
        }
    }

    internal fun retainSourceOverrides(owner: SceneObject) {
        if (!owner.sourceReady) return
        val captured = captureOps(owner, projection = ComponentProjection.RELOAD)
        owner.unresolvedOps = captured.takeIf { it.isNotEmpty() }
        owner.deferredSyncOnly = false
        owner.sourceReady = false
    }

    fun applyForEditor(
        owner: SceneObject,
        ops: List<PrefabOp>,
        basePending: Boolean,
        diagnostics: MutableList<PrefabDiagnostic>,
    ) {
        val authored = HashMap<List<String>, SceneObject>()
        val deferred = HashSet<List<String>>()
        for ((index, original) in ops.withIndex()) {
            val op = if (original is PrefabOp.SetComponent) {
                original.copy(component = SceneComponentData.resolveSelf(original.component, owner))
            } else original
            val path = op.targetPath
            when (val target = resolveTarget(owner, path, authored, deferred)) {
                is TargetResolution.Deferred -> {
                    target.enqueue(op, syncOnly = false)
                    if (op is PrefabOp.AddNode) deferred += path + op.name
                }
                TargetResolution.Missing -> if (!basePending) {
                    val message = if (op is PrefabOp.AddNode) "Missing parent $path" else "Missing node $path"
                    diagnostics += PrefabDiagnostic("<editor>", index, original, PrefabDiagnosticKind.MISSING_TARGET_NODE, message)
                }
                is TargetResolution.Found -> {
                    val node = target.node
                    if (op is PrefabOp.RemoveComponent && (if (op.isScene) node.scene else node.bindingOwner(op.id)).component(op.id) == null &&
                        !basePending && !target.pendingSource) {
                        diagnostics += PrefabDiagnostic(
                            "<editor>", index, original, PrefabDiagnosticKind.MISSING_COMPONENT, "Missing component ${op.id}",
                        )
                    }
                    applyResolved(node, op, syncOnly = false, authored)
                }
            }
        }
    }

    private fun TargetResolution.Deferred.enqueue(op: PrefabOp, syncOnly: Boolean) {
        if (mount.unresolvedOps == null || syncOnly) mount.deferredSyncOnly = syncOnly
        mount.unresolvedOps = mount.unresolvedOps.orEmpty() + op.replacePathPrefix(mountPath, emptyList())
    }

    internal fun applyDeferredOverrides(
        owner: SceneObject,
        syncOnly: Boolean,
        logDropped: Boolean = true,
    ): List<String> {
        val pending = owner.unresolvedOps ?: return emptyList()
        val remaining = ArrayList<PrefabOp>()
        val droppedPaths = ArrayList<String>()
        val authoredByPath = HashMap<List<String>, SceneObject>()
        val deferredAuthored = HashSet<List<String>>()
        var nextIndex = 0
        try {
            while (nextIndex < pending.size) {
                val op = pending[nextIndex]
                val targetPath = op.targetPath
                when (val walk = resolveTarget(owner, targetPath, authoredByPath, deferredAuthored)) {
                    is TargetResolution.Deferred -> {
                        if (walk.mount === owner) remaining += op
                        else walk.enqueue(op, syncOnly)
                        if (op is PrefabOp.AddNode) deferredAuthored += targetPath + op.name
                    }
                    TargetResolution.Missing -> {
                        if (owner.sourceReady) droppedPaths += formatOverridePath(targetPath) else remaining += op
                    }
                    is TargetResolution.Found -> applyResolved(walk.node, op, syncOnly, authoredByPath)
                }
                nextIndex++
            }
        } finally {
            while (nextIndex < pending.size) remaining += pending[nextIndex++]
            owner.unresolvedOps = remaining.takeIf { it.isNotEmpty() }
            if (logDropped) warnDropped(owner.name, droppedPaths)
        }
        return droppedPaths
    }

    private fun applyResolved(
        target: SceneObject,
        op: PrefabOp,
        syncOnly: Boolean,
        authoredByPath: MutableMap<List<String>, SceneObject>,
    ) {
        when (op) {
            is PrefabOp.AddNode -> {
                if (op.name.isBlank()) return
                val child = authoredByPath[op.parent + op.name] ?: target.child(op.name)?.takeUnless { it.isImported }
                    ?: target.create(target.uniqueChildName(op.name))
                child.applyAuthoredPose(op.pose?.let(SceneTransformSerializer::readPose) ?: child.baseTransform(), replicate = false)
                child.enabled = op.enabled
                val source = op.source?.takeIf(String::isNotBlank)?.let(::SceneSource)
                if (child.sceneSource != source && (source == null || !child.hasSourceCycle(source))) child.setSceneSource(source)
                if (child.sceneSource != null && !child.sourceReady) child.mountSceneSource()
                authoredByPath[op.parent + op.name] = child
            }
            is PrefabOp.SetPose -> SceneTransformSerializer.readPose(op.pose)?.let { target.applyAuthoredPose(it, replicate = false) }
            is PrefabOp.SetEnabled -> target.enabled = op.enabled
            is PrefabOp.SetSource -> {
                val src = op.source?.takeIf(String::isNotBlank)?.let(::SceneSource)
                if (!target.isSynthetic && (src == null || src == target.sceneSource || !target.hasSourceCycle(src))) {
                    target.setSceneSourceOverride(src)
                }
            }
            is PrefabOp.SetComponent -> SceneComponentData.applyEntry(target.placementOwner(op.component, op.isScene), op.id, op.component, syncOnly)
            is PrefabOp.RemoveComponent -> {
                val owner = if (op.isScene) target.requireSceneOwner() else target.bindingOwner(op.id)
                if (!syncOnly || !owner.isLocal(op.id) && owner.component(op.id)?.let(SceneComponentData::synced) == true) {
                    owner.detach(op.id)
                }
            }
        }
    }

    private fun resolveTarget(
        root: SceneObject,
        path: List<String>,
        authoredByPath: Map<List<String>, SceneObject>,
        deferredAuthoredPaths: Set<List<String>>,
    ): TargetResolution {
        var current = root
        var lastMount: SceneObject? = if (root.sceneSource != null && !root.sourceReady) root else null
        var lastMountLen = 0
        for (i in path.indices) {
            val prefix = path.subList(0, i + 1)
            val next = authoredByPath[prefix] ?: current.child(path[i])
            if (next == null) {
                return when {
                    prefix in deferredAuthoredPaths && lastMount != null -> TargetResolution.Deferred(lastMount, path.subList(0, lastMountLen))
                    current.sceneSource != null && !current.sourceReady -> TargetResolution.Deferred(current, path.subList(0, i))
                    lastMount != null && !current.enclosingSourceReady() -> TargetResolution.Deferred(lastMount, path.subList(0, lastMountLen))
                    else -> TargetResolution.Missing
                }
            }
            current = next
            if (current.sceneSource != null && !current.sourceReady) {
                lastMount = current
                lastMountLen = i + 1
            }
        }
        return TargetResolution.Found(current, lastMount != null)
    }

    private fun filterOpForSync(op: PrefabOp, syncOnly: Boolean): PrefabOp? =
        if (syncOnly && op is PrefabOp.SetComponent) {
            SceneComponentData.forNetwork(op.component)?.let { op.copy(component = it) }
        } else op

    private fun warnDropped(ownerName: String, droppedPaths: List<String>) {
        if (droppedPaths.isEmpty()) return
        HollowEngine.LOGGER.warn(
            "Dropping {} unresolved override(s) under '{}': target node(s) no longer exist [{}]",
            droppedPaths.size, ownerName, droppedPaths.joinToString(", "),
        )
    }

    internal fun formatOverridePath(path: List<String>): String = path.joinToString("/")

}
