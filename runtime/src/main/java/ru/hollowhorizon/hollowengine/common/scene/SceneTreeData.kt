package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import java.util.*

internal data class SceneTreePayload(
    val name: String? = null,
    val enabled: Boolean? = null,
    val pose: TrsTransformF? = null,
    val base: SceneSource? = null,
    val ops: List<PrefabOp> = emptyList(),
    val hasPlacementHeader: Boolean = false,
)

private sealed interface TargetResolution {
    data class Found(val node: SceneObject) : TargetResolution
    data class Deferred(val mount: SceneObject, val mountPath: List<String>) : TargetResolution
    data object Missing : TargetResolution
}

private class NodePatch {
    val components = CompoundTag()
    val removedDefaults = LinkedHashSet<UUID>()
    var pose: TrsTransformF? = null
    var hasPose = false
    var enabled: Boolean? = null
    var hasEnabled = false
    var hasSource = false
}

/** Tree snapshots for editing, transfer and replication. World saves use [SceneWorldData]. */
internal object SceneTreeData {
    private val payloadKeys = setOf("base", "ops", "name", "enabled", "pose")

    fun write(root: SceneObject, syncOnly: Boolean): CompoundTag = write(root, ComponentProjection.snapshot(syncOnly))

    private fun write(root: SceneObject, projection: ComponentProjection): CompoundTag {
        val ops = captureOps(root, projection = projection)
        return CompoundTag().apply {
            root.sceneSource?.let { putString("base", it.location) }
            if (ops.isNotEmpty()) put("ops", NBTFormat.serialize(prefabOpListSerializer, ops))
        }
    }

    fun writeNode(node: SceneObject, syncOnly: Boolean) = writeNode(node, ComponentProjection.snapshot(syncOnly))

    fun writeNode(node: SceneObject, projection: ComponentProjection): CompoundTag = write(node, projection).apply {
        putString("name", node.name)
        if (!node.enabled) putBoolean("enabled", false)
        node.poseOverride()?.let { put("pose", writePose(it)) }
    }

    fun branchTag(
        name: String,
        base: String? = null,
        enabled: Boolean = true,
        pose: TrsTransformF? = null,
        ops: List<PrefabOp> = emptyList(),
    ): CompoundTag = CompoundTag().apply {
        putString("name", name)
        if (!enabled) putBoolean("enabled", false)
        pose?.takeUnless { it.hasIdentityPose() }?.let { put("pose", writePose(it)) }
        base?.takeIf(String::isNotBlank)?.let { putString("base", it) }
        if (ops.isNotEmpty()) put("ops", NBTFormat.serialize(prefabOpListSerializer, ops))
    }

    internal fun readPayload(data: CompoundTag): SceneTreePayload {
        if (data.isEmpty) return SceneTreePayload()
        require(data.allKeys.all { it in payloadKeys }) { "Unsupported scene tree format" }
        val hasPlacementHeader = data.contains("name")
        val name = data.getString("name").takeIf { hasPlacementHeader }
        val enabled = if (data.contains("enabled")) data.getBoolean("enabled") else null
        val pose = (data.get("pose") as? CompoundTag)?.let { readPose(it) }
        val base = data.getString("base").takeIf(String::isNotBlank)?.let(::SceneSource)
        val rawOps = data.get("ops") as? ListTag
        val ops = if (rawOps.isNullOrEmpty()) emptyList()
        else NBTFormat.deserialize(prefabOpListSerializer, rawOps)
        return SceneTreePayload(name, enabled, pose, base, ops, hasPlacementHeader)
    }

    internal fun captureOps(
        owner: SceneObject,
        projection: ComponentProjection = ComponentProjection.CONFIGURATION,
        includeSelfComponents: Boolean = true,
        includeDirectAuthoredChildren: Boolean = true,
        includePendingSourceOps: Boolean = false,
    ): List<PrefabOp> = ArrayList<PrefabOp>().also { ops ->
        captureNode(
            node = owner,
            path = emptyList(),
            isRoot = true,
            projection = projection,
            includeSelfComponents = includeSelfComponents,
            includeDirectAuthoredChildren = includeDirectAuthoredChildren,
            includePendingSourceOps = includePendingSourceOps,
            ops = ops,
        )
    }

    private fun captureNode(
        node: SceneObject,
        path: List<String>,
        isRoot: Boolean,
        projection: ComponentProjection,
        includeSelfComponents: Boolean,
        includeDirectAuthoredChildren: Boolean,
        includePendingSourceOps: Boolean,
        ops: MutableList<PrefabOp>,
    ) {
        val syncOnly = projection == ComponentProjection.NETWORK
        if (!node.isImported) {
            if (!isRoot) {
                val poseTag = node.poseOverride()?.let(::writePose)
                ops += PrefabOp.AddNode(path.dropLast(1), node.name, poseTag, node.enabled, node.sceneSource?.location)
            }
        } else {
            node.poseOverride()?.let {
                ops += PrefabOp.SetPose(path, writePose(it))
            }
            if (node.enabled != node.defaultEnabled) ops += PrefabOp.SetEnabled(path, node.enabled)
            if (!isRoot && node.isSceneSourceOverridden) ops += PrefabOp.SetSource(path, node.sceneSource?.location)
        }

        if (!isRoot || includeSelfComponents) {
            for (removedId in node.removedDefaults.orEmpty()) {
                if (!syncOnly || node.defaultComponentEntry(removedId)?.value?.let(SceneComponentData::synced) != false) {
                    ops += PrefabOp.RemoveComponent(path, removedId)
                }
            }
            for ((compId, value) in node.persistentComponents()) {
                if (projection == ComponentProjection.RELOAD && value is Component && node.defaultComponentEntry(compId) != null) continue
                if (node.isUnchangedDefault(compId, value)) continue
                SceneComponentData.encode(value, node.componentEnabled(compId), projection)?.let { encoded ->
                    ops += PrefabOp.SetComponent(path, compId, encoded)
                }
            }
        }

        node.unresolvedOps?.forEach { deferred ->
            filterOpForSync(deferred, syncOnly)?.let { ops += it.replacePathPrefix(emptyList(), path) }
        }
        if (includePendingSourceOps && !node.isImported && node.sceneSource != null && !node.sourceReady) {
            node.pendingSourceOps?.forEach { pending ->
                filterOpForSync(pending, syncOnly)?.let { ops += it.replacePathPrefix(emptyList(), path) }
            }
        }

        for (child in node.children) {
            if (!child.isImported && isRoot && !includeDirectAuthoredChildren) continue
            captureNode(child, path + child.name, false, projection, true, true, includePendingSourceOps, ops)
        }
    }

    fun apply(root: SceneObject, data: CompoundTag, syncOnly: Boolean) {
        applyPayload(root, readPayload(data), syncOnly)
    }

    internal fun applyPayload(root: SceneObject, payload: SceneTreePayload, syncOnly: Boolean) = root.scene.loadComponents {
        restorePayload(root, payload, syncOnly)
    }

    private fun restorePayload(root: SceneObject, payload: SceneTreePayload, syncOnly: Boolean) {
        var rootPose: PrefabOp.SetPose? = null
        var rootEnabled: PrefabOp.SetEnabled? = null
        var rootSource: PrefabOp.SetSource? = null
        val incomingPaths = HashSet<List<String>>()
        for (op in payload.ops) {
            when (op) {
                is PrefabOp.AddNode -> incomingPaths += op.parent + op.name
                is PrefabOp.SetPose -> if (op.path.isEmpty()) rootPose = op
                is PrefabOp.SetEnabled -> if (op.path.isEmpty()) rootEnabled = op
                is PrefabOp.SetSource -> if (op.path.isEmpty()) rootSource = op
                else -> Unit
            }
        }

        val effectivePose = rootPose?.let { readPose(it.pose) } ?: payload.pose
        val enabled = rootEnabled?.enabled ?: payload.enabled
        val effectiveBase = if (rootSource != null) {
            rootSource.source?.takeIf(String::isNotBlank)?.let(::SceneSource)
        } else {
            payload.base
        }
        if (!root.isImported) {
            payload.name?.takeIf(String::isNotBlank)?.let { targetName ->
                if (root.name != targetName) root.rename(targetName)
            }
        }
        applyNodePlacement(
            node = root,
            pose = effectivePose,
            enabled = enabled ?: if (root.isImported) root.defaultEnabled else null,
            clearPoseIfMissing = root.isImported || payload.hasPlacementHeader,
        )
        if (!root.isSynthetic && root.sceneSource != effectiveBase) root.setSceneSource(effectiveBase)

        root.scene.mutate {
            val failures = SceneFailures()
            prune(root, emptyList(), incomingPaths, failures)
            failures.throwIfAny()
        }

        val authoredByPath = HashMap<List<String>, SceneObject>().apply { put(emptyList(), root) }
        val keptAuthoredByParent = IdentityHashMap<SceneObject, MutableList<SceneObject>>()
        val deferredAuthored = HashSet<List<String>>()
        val deferredByMount = IdentityHashMap<SceneObject, MutableList<PrefabOp>>()
        val patches = IdentityHashMap<SceneObject, NodePatch>()
        val droppedPaths = ArrayList<String>()

        for (op in payload.ops) {
            if (op is PrefabOp.AddNode) {
                if (op.name.isBlank()) continue
                val fullPath = op.parent + op.name
                when (val walk = resolveTarget(root, op.parent, authoredByPath, deferredAuthored)) {
                    is TargetResolution.Deferred -> {
                        deferredByMount.getOrPut(walk.mount) { ArrayList() } += op.replacePathPrefix(walk.mountPath, emptyList())
                        deferredAuthored += fullPath
                    }
                    TargetResolution.Missing -> if (op.parent.isNotEmpty()) droppedPaths += formatOverridePath(op.parent)
                    is TargetResolution.Found -> {
                        val parentNode = walk.node
                        val existing = parentNode.child(op.name)
                        val child = when {
                            existing != null && !existing.isImported -> existing
                            existing != null -> throw IllegalStateException("Sibling conflict on '${parentNode.name}' for '${op.name}'")
                            else -> parentNode.create(op.name)
                        }
                        applyAuthoredPlacement(child, op)
                        keptAuthoredByParent.getOrPut(parentNode) { ArrayList() } += child
                        authoredByPath[fullPath] = child
                    }
                }
                continue
            }

            val path = op.targetPath
            if (path.isEmpty() && (op is PrefabOp.SetPose || op is PrefabOp.SetEnabled || op is PrefabOp.SetSource)) continue
            when (val walk = resolveTarget(root, path, authoredByPath, deferredAuthored)) {
                is TargetResolution.Deferred ->
                    deferredByMount.getOrPut(walk.mount) { ArrayList() } += op.replacePathPrefix(walk.mountPath, emptyList())
                TargetResolution.Missing -> droppedPaths += formatOverridePath(path)
                is TargetResolution.Found -> {
                    val target = walk.node
                    val patch = patches.getOrPut(target) { NodePatch() }
                    when (op) {
                        is PrefabOp.SetPose -> {
                            patch.pose = readPose(op.pose)
                            patch.hasPose = true
                        }
                        is PrefabOp.SetEnabled -> {
                            patch.enabled = op.enabled
                            patch.hasEnabled = true
                        }
                        is PrefabOp.SetSource -> {
                            val nextSource = op.source?.takeIf(String::isNotBlank)?.let(::SceneSource)
                            patch.hasSource = true
                            if (!target.isSynthetic) target.setSceneSourceOverride(nextSource)
                        }
                        is PrefabOp.SetComponent -> {
                            patch.removedDefaults.remove(op.id)
                            patch.components.put(op.id.toString(), op.component.copy())
                        }
                        is PrefabOp.RemoveComponent -> {
                            patch.components.remove(op.id.toString())
                            patch.removedDefaults.add(op.id)
                        }
                        is PrefabOp.AddNode -> Unit
                    }
                }
            }
        }

        if (keptAuthoredByParent.isNotEmpty()) {
            root.scene.mutate {
                for ((parent, ordered) in keptAuthoredByParent) parent.orderReconciledChildren(ordered)
            }
        }

        reconcileSubtree(root, isRoot = true, patches = patches, deferredByMount = deferredByMount, syncOnly = syncOnly)
        warnDropped(root.name, droppedPaths)
        if (!syncOnly && !root.scene.context.preserveUnresolvedBindings && SceneBindingsLifecycle.areResourcesLoaded(root.scene.context.side)) {
            SceneBindingCleanup.cleanupBranch(root, log = true)
        }
    }

    private fun reconcileSubtree(
        node: SceneObject,
        isRoot: Boolean,
        patches: IdentityHashMap<SceneObject, NodePatch>,
        deferredByMount: IdentityHashMap<SceneObject, MutableList<PrefabOp>>,
        syncOnly: Boolean,
    ) {
        if (node.isRemoved) return
        val patch = patches[node]
        if (!isRoot && node.isImported) {
            applyNodePlacement(
                node = node,
                pose = if (patch?.hasPose == true) patch.pose else null,
                enabled = if (patch?.hasEnabled == true) patch.enabled else node.defaultEnabled,
                clearPoseIfMissing = true,
            )
            if (patch?.hasSource != true) node.resetSceneSourceOverride()
        }
        if (node.sourceMount != null || deferredByMount.containsKey(node)) {
            node.deferredSyncOnly = syncOnly
            val nextDeferred = deferredByMount[node]?.takeIf { it.isNotEmpty() }
            if (node.unresolvedOps != nextDeferred) {
                node.unresolvedOps = nextDeferred
                node.hierarchyChanged(true)
            }
        }
        SceneComponentData.apply(node, patch?.components ?: CompoundTag(), syncOnly, patch?.removedDefaults ?: emptySet())
        for (child in node.children.toList()) {
            if (!child.isRemoved) reconcileSubtree(child, false, patches, deferredByMount, syncOnly)
        }
    }

    internal fun retainSourceOverrides(owner: SceneObject) {
        if (!owner.sourceReady) return
        val existing = owner.unresolvedOps.orEmpty()
        val captured = captureOps(owner, projection = ComponentProjection.RELOAD, includeSelfComponents = false, includeDirectAuthoredChildren = false)
        owner.unresolvedOps = (existing + captured).takeIf { it.isNotEmpty() }
        owner.deferredSyncOnly = false
        owner.sourceReady = false
    }

    internal fun applyDeferredOverrides(
        owner: SceneObject,
        syncOnly: Boolean,
        logDropped: Boolean = true,
    ): List<String> {
        val pending = owner.unresolvedOps ?: return emptyList()
        val remaining = ArrayList<PrefabOp>()
        val droppedPaths = ArrayList<String>()
        val authoredByPath = HashMap<List<String>, SceneObject>().apply { put(emptyList(), owner) }
        val deferredAuthored = HashSet<List<String>>()
        var nextIndex = 0
        try {
            while (nextIndex < pending.size) {
                val op = pending[nextIndex]
                val targetPath = op.targetPath
                when (val walk = resolveTarget(owner, targetPath, authoredByPath, deferredAuthored)) {
                    is TargetResolution.Deferred -> {
                        if (walk.mount === owner) remaining += op
                        else walk.mount.unresolvedOps = walk.mount.unresolvedOps.orEmpty() + op.replacePathPrefix(walk.mountPath, emptyList())
                        if (op is PrefabOp.AddNode) deferredAuthored += targetPath + op.name
                    }
                    TargetResolution.Missing -> {
                        if (owner.sourceReady) droppedPaths += formatOverridePath(targetPath) else remaining += op
                    }
                    is TargetResolution.Found -> applySingleDeferredOp(walk.node, op, syncOnly, authoredByPath)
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

    private fun applySingleDeferredOp(
        target: SceneObject,
        op: PrefabOp,
        syncOnly: Boolean,
        authoredByPath: MutableMap<List<String>, SceneObject>,
    ) {
        when (op) {
            is PrefabOp.AddNode -> {
                if (op.name.isBlank()) return
                val child = target.child(op.name)?.takeUnless { it.isImported }
                    ?: target.create(PrefabOpApplier.uniqueChildName(target, op.name))
                applyAuthoredPlacement(child, op)
                authoredByPath[op.parent + child.name] = child
            }
            is PrefabOp.SetPose -> readPose(op.pose)?.let { applyNodePlacement(target, it, enabled = null, clearPoseIfMissing = false) }
            is PrefabOp.SetEnabled -> target.enabled = op.enabled
            is PrefabOp.SetSource -> {
                val src = op.source?.takeIf(String::isNotBlank)?.let(::SceneSource)
                if (!target.isSynthetic) target.setSceneSourceOverride(src)
            }
            is PrefabOp.SetComponent -> {
                if (!SceneComponentData.set(target, op.id, op.component, syncOnly, replace = true) && !syncOnly && target.component(op.id) == null) {
                    SceneComponentData.restoreUnknown(target, op.id, op.component)
                }
            }
            is PrefabOp.RemoveComponent -> {
                if (!syncOnly || target.defaultComponentEntry(op.id)?.value?.let(SceneComponentData::synced) != false) target.detach(op.id)
            }
        }
    }

    private fun applyAuthoredPlacement(node: SceneObject, op: PrefabOp.AddNode) {
        applyNodePlacement(node, op.pose?.let(::readPose), op.enabled, clearPoseIfMissing = true)
        val source = op.source?.takeIf(String::isNotBlank)?.let(::SceneSource)
        if (!node.isSynthetic && node.sceneSource != source) node.setSceneSource(source)
    }

    private fun applyNodePlacement(node: SceneObject, pose: TrsTransformF?, enabled: Boolean?, clearPoseIfMissing: Boolean) {
        if (pose != null || clearPoseIfMissing) node.localTransform.set(pose ?: node.baseTransform())
        if (enabled != null) node.enabled = enabled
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
        return TargetResolution.Found(current)
    }

    private fun filterOpForSync(op: PrefabOp, syncOnly: Boolean): PrefabOp? =
        if (syncOnly && op is PrefabOp.SetComponent) {
            SceneComponentData.forNetwork(op.component)?.let { op.copy(component = it) }
        } else op

    private fun prune(node: SceneObject, prefix: List<String>, incomingPaths: Set<List<String>>, failures: SceneFailures) {
        for (child in node.children.toList()) {
            val childPath = prefix + child.name
            if (!child.isImported && childPath !in incomingPaths) child.removeInternal(failures)
            else prune(child, childPath, incomingPaths, failures)
        }
    }

    private fun warnDropped(ownerName: String, droppedPaths: List<String>) {
        if (droppedPaths.isEmpty()) return
        HollowEngine.LOGGER.warn(
            "Dropping {} unresolved override(s) under '{}': target node(s) no longer exist [{}]",
            droppedPaths.size, ownerName, droppedPaths.joinToString(", "),
        )
    }

    internal fun formatOverridePath(path: List<String>): String = path.joinToString("/")

    fun writePose(transform: TrsTransformF): CompoundTag =
        NBTFormat.omittingDefaults.serialize(SceneTransformSerializer, transform) as CompoundTag

    fun readPose(tag: CompoundTag, destination: TrsTransformF = TrsTransformF()): TrsTransformF? =
        runCatching { NBTFormat.deserialize(SceneTransformSerializer, tag) }.getOrNull()?.copyValidatedPoseTo(destination)
}
