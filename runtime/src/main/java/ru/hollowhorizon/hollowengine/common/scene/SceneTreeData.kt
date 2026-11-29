package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.builtins.ListSerializer
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.scene.migration.LegacySceneTreeMigration
import ru.hollowhorizon.hollowengine.common.scene.migration.applyLegacySceneComponents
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
    data class Deferred(val mount: SceneObject, val mountPath: List<ScenePathSegment>) : TargetResolution
    data object Missing : TargetResolution
}

private data class ChildSpec(
    val id: UUID,
    val name: String,
    val pose: CompoundTag?,
    val enabled: Boolean,
    val prefab: String?,
)

private fun PrefabOp.asChildSpec(): ChildSpec? = when (this) {
    is PrefabOp.AddNode -> ChildSpec(id, name, pose, enabled, null)
    is PrefabOp.MountPrefab -> ChildSpec(id, name, pose, enabled, prefab)
    else -> null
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

/**
 * Serializes and reconciles persistent [SceneObject] subtrees in the unified `base + ops` format,
 * with read-only migration for legacy tree NBT via [LegacySceneTreeMigration].
 */
internal object SceneTreeData {
    val importedPathSerializer = ListSerializer(ScenePathSegment.serializer())

    fun write(root: SceneObject, syncOnly: Boolean): CompoundTag {
        val ops = captureOps(root, syncOnly = syncOnly, includePendingSourceOps = false)
        return CompoundTag().apply {
            root.sceneSource?.let { putString("base", it.location) }
            if (ops.isNotEmpty()) put("ops", NBTFormat.serialize(prefabOpListSerializer, ops))
        }
    }

    fun writeNode(node: SceneObject, syncOnly: Boolean): CompoundTag = write(node, syncOnly).apply {
        putString("name", node.name)
        if (!node.enabled) putBoolean("enabled", false)
        node.localTransform.takeUnless { it.hasIdentityPose() }?.let { put("pose", writePose(it)) }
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
        if (LegacySceneTreeMigration.isLegacyTreeTag(data)) return LegacySceneTreeMigration.readLegacyTree(data)
        val hasPlacementHeader = data.contains("name")
        val name = data.getString("name").takeIf { hasPlacementHeader }
        val enabled = if (data.contains("enabled")) data.getBoolean("enabled") else null
        val pose = (data.get("pose") as? CompoundTag)?.let { readPose(it) }
        val base = data.getString("base").takeIf(String::isNotBlank)?.let(::SceneSource)
        val rawOps = data.get("ops") as? ListTag
        val ops = if (!rawOps.isNullOrEmpty()) NBTFormat.deserialize(prefabOpListSerializer, rawOps) else emptyList()
        return SceneTreePayload(name, enabled, pose, base, ops, hasPlacementHeader)
    }

    internal fun captureOps(
        owner: SceneObject,
        syncOnly: Boolean,
        includeSelfComponents: Boolean = true,
        includeDirectAuthoredChildren: Boolean = true,
        includePendingSourceOps: Boolean = false,
    ): List<PrefabOp> = ArrayList<PrefabOp>().also { ops ->
        captureNode(
            node = owner,
            path = emptyList(),
            isRoot = true,
            syncOnly = syncOnly,
            includeSelfComponents = includeSelfComponents,
            includeDirectAuthoredChildren = includeDirectAuthoredChildren,
            includePendingSourceOps = includePendingSourceOps,
            ops = ops,
        )
    }

    private fun captureNode(
        node: SceneObject,
        path: List<ScenePathSegment>,
        isRoot: Boolean,
        syncOnly: Boolean,
        includeSelfComponents: Boolean,
        includeDirectAuthoredChildren: Boolean,
        includePendingSourceOps: Boolean,
        ops: MutableList<PrefabOp>,
    ) {
        if (!isRoot && !node.isPersistent) return
        val id = node.createdId
        if (id != null) {
            if (!isRoot) {
                val poseTag = node.localTransform.takeUnless { it.hasIdentityPose() }?.let(::writePose)
                val prefab = node.sceneSource?.location
                ops += if (prefab != null) {
                    PrefabOp.MountPrefab(path.dropLast(1), node.name, prefab, poseTag, node.enabled, id)
                } else {
                    PrefabOp.AddNode(path.dropLast(1), node.name, poseTag, node.enabled, id)
                }
            }
        } else {
            if (node.isRestTransformOverridden()) ops += PrefabOp.SetPose(path, writePose(node.localTransform))
            if (node.enabled != node.defaultEnabled) ops += PrefabOp.SetEnabled(path, node.enabled)
            if (!node.sourceManagedSources && node.sceneSource != null) ops += PrefabOp.SetSource(path, node.sceneSource?.location)
        }

        if (!isRoot || includeSelfComponents) {
            for (removedId in node.removedDefaults.orEmpty()) {
                if (!syncOnly || node.defaultComponentEntry(removedId)?.value?.let(SceneComponentData::synced) != false) {
                    ops += PrefabOp.RemoveComponent(path, removedId)
                }
            }
            for ((compId, value) in node.persistedComponents()) {
                val persisted = if (!syncOnly) node.componentLifecycle(compId)?.onSerialize(value) ?: value else value
                if (node.isUnchangedDefault(compId, persisted)) continue
                SceneComponentData.encode(persisted, node.persistedComponentEnabled(compId), syncOnly)?.let { encoded ->
                    ops += PrefabOp.SetComponent(path, compId, encoded)
                }
            }
        }

        node.unresolvedOps?.forEach { deferred ->
            filterOpForSync(deferred, syncOnly)?.let { ops += it.replacePathPrefix(emptyList(), path) }
        }
        if (includePendingSourceOps && id != null && node.sceneSource != null && !node.sourceReady) {
            node.pendingSourceOps?.forEach { pending ->
                filterOpForSync(pending, syncOnly)?.let { ops += it.replacePathPrefix(emptyList(), path) }
            }
        }

        val usedByName = HashMap<String, MutableSet<Int>>()
        for (child in node.children) {
            if (child.isPersistent && child.createdId == null) {
                child.importedOccurrence?.let { occ -> usedByName.getOrPut(child.name) { HashSet() }.add(occ) }
            }
        }
        for (child in node.children) {
            if (!child.isPersistent) continue
            val segment = if (child.createdId != null) {
                if (isRoot && !includeDirectAuthoredChildren) continue
                allocateAuthoredSegment(child.name, usedByName)
            } else {
                ScenePathSegment(child.name, checkNotNull(child.importedOccurrence))
            }
            captureNode(child, path + segment, false, syncOnly, true, true, includePendingSourceOps, ops)
        }
    }

    fun apply(root: SceneObject, data: CompoundTag, syncOnly: Boolean) {
        if (LegacySceneTreeMigration.isLegacyBareComponents(data)) {
            applyLegacySceneComponents(root, data, syncOnly)
            return
        }
        applyPayload(root, readPayload(data), syncOnly)
    }

    internal fun applyPayload(root: SceneObject, payload: SceneTreePayload, syncOnly: Boolean) {
        var rootPose: PrefabOp.SetPose? = null
        var rootEnabled: PrefabOp.SetEnabled? = null
        var rootSource: PrefabOp.SetSource? = null
        val incomingAuthoredIds = HashSet<UUID>()
        for (op in payload.ops) {
            when (op) {
                is PrefabOp.AddNode -> incomingAuthoredIds += op.id
                is PrefabOp.MountPrefab -> incomingAuthoredIds += op.id
                is PrefabOp.SetPose -> if (op.path.isEmpty()) rootPose = op
                is PrefabOp.SetEnabled -> if (op.path.isEmpty()) rootEnabled = op
                is PrefabOp.SetSource -> if (op.path.isEmpty()) rootSource = op
                else -> Unit
            }
        }

        val effectivePose = rootPose?.let { readPose(it.pose) } ?: payload.pose
        val effectiveEnabled = rootEnabled?.enabled ?: payload.enabled
        val effectiveBase = if (rootSource != null) {
            rootSource.source?.takeIf(String::isNotBlank)?.let(::SceneSource)
        } else {
            payload.base
        }
        if (root.createdId != null) {
            payload.name?.takeIf(String::isNotBlank)?.let { targetName ->
                if (root.name != targetName) root.rename(targetName)
            }
        }
        applyNodePlacement(
            node = root,
            pose = effectivePose,
            enabled = effectiveEnabled ?: if (root.createdId == null) root.defaultEnabled else null,
            clearPoseIfMissing = root.createdId == null || payload.hasPlacementHeader,
        )
        if (!root.isSynthetic && root.sceneSource != effectiveBase) root.setSceneSource(effectiveBase)

        val unlinkedNodes = LinkedHashSet<SceneObject>()
        val movedNodes = LinkedHashSet<SceneObject>()
        root.scene.mutate {
            unlinkSurvivorsUnderPrunedAncestors(root, incomingAuthoredIds, unlinkedNodes, ancestorPruned = false)
            val failures = SceneFailures()
            prune(root, incomingAuthoredIds, failures)
            for (unlinked in unlinkedNodes) prune(unlinked, incomingAuthoredIds, failures)
            failures.throwIfAny()
        }

        val authoredByPath = HashMap<List<ScenePathSegment>, SceneObject>().apply { put(emptyList(), root) }
        val usedOccByParent = IdentityHashMap<SceneObject, MutableMap<String, MutableSet<Int>>>()
        val keptAuthoredByParent = IdentityHashMap<SceneObject, MutableList<SceneObject>>()
        val deferredOcc = HashMap<List<ScenePathSegment>, MutableMap<String, MutableSet<Int>>>()
        val deferredAuthored = HashSet<List<ScenePathSegment>>()
        val deferredByMount = IdentityHashMap<SceneObject, MutableList<PrefabOp>>()
        val patches = IdentityHashMap<SceneObject, NodePatch>()
        val droppedPaths = ArrayList<String>()
        val seenCreatedIds = HashSet<UUID>()

        for (op in payload.ops) {
            val childSpec = op.asChildSpec()
            if (childSpec != null) {
                if (childSpec.name.isBlank() || !seenCreatedIds.add(childSpec.id)) continue
                val existing = root.scene.resolve(SceneAddress(childSpec.id))
                if (existing === root || (existing != null && existing !in unlinkedNodes &&
                        (!existing.isPersistent || root.resolveEditTarget(SceneAddress(childSpec.id)) == null))
                ) {
                    continue
                }
                when (val walk = resolveTarget(root, op.targetPath, authoredByPath, deferredAuthored)) {
                    is TargetResolution.Deferred -> {
                        deferredByMount.getOrPut(walk.mount) { ArrayList() } += op.replacePathPrefix(walk.mountPath, emptyList())
                        recordDeferredAuthored(op.targetPath, childSpec.name, deferredAuthored, deferredOcc)
                    }
                    TargetResolution.Missing -> if (op.targetPath.isNotEmpty()) droppedPaths += formatOverridePath(op.targetPath)
                    is TargetResolution.Found -> {
                        val parentNode = walk.node
                        val seg = allocateSegmentForParent(parentNode, childSpec.name, usedOccByParent)
                        val child = reconcileAuthoredChild(
                            root, parentNode, existing, childSpec, unlinkedNodes, movedNodes,
                        )
                        applyNodePlacement(
                            node = child,
                            pose = childSpec.pose?.let(::readPose) ?: TrsTransformF(),
                            enabled = childSpec.enabled,
                            clearPoseIfMissing = false,
                        )
                        val desiredSrc = childSpec.prefab?.takeIf(String::isNotBlank)?.let(::SceneSource)
                        if (!child.isSynthetic && child.sceneSource != desiredSrc) child.setSceneSource(desiredSrc)
                        keptAuthoredByParent.getOrPut(parentNode) { ArrayList() } += child
                        authoredByPath[op.targetPath + seg] = child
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
                            if (!target.isSynthetic && target.sceneSource != nextSource) target.setSceneSource(nextSource)
                        }
                        is PrefabOp.SetComponent -> {
                            patch.removedDefaults.remove(op.id)
                            patch.components.put(op.id.toString(), op.component.copy())
                        }
                        is PrefabOp.RemoveComponent -> {
                            patch.components.remove(op.id.toString())
                            patch.removedDefaults.add(op.id)
                        }
                        is PrefabOp.AddNode, is PrefabOp.MountPrefab -> Unit
                    }
                }
            }
        }

        if (unlinkedNodes.isNotEmpty() || keptAuthoredByParent.isNotEmpty()) {
            val failures = SceneFailures()
            root.scene.mutate {
                for (orphan in unlinkedNodes) if (!orphan.isRemoved) orphan.removeInternal(failures)
                for ((parent, ordered) in keptAuthoredByParent) parent.orderReconciledChildren(ordered)
            }
            failures.throwIfAny()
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
        if (node.isRemoved || (!isRoot && !node.isPersistent)) return
        val patch = patches[node]
        if (!isRoot && node.createdId == null) {
            applyNodePlacement(
                node = node,
                pose = if (patch?.hasPose == true) patch.pose else null,
                enabled = if (patch?.hasEnabled == true) patch.enabled else node.defaultEnabled,
                clearPoseIfMissing = true,
            )
            if (patch?.hasSource != true && !node.sourceManagedSources && node.sceneSource != null) node.setSceneSource(null)
        }
        if (node.sourceMount != null || deferredByMount.containsKey(node)) {
            node.deferredSyncOnly = syncOnly
            val nextDeferred = deferredByMount[node]?.takeIf { it.isNotEmpty() }
            if (node.unresolvedOps != nextDeferred) {
                node.unresolvedOps = nextDeferred
                node.markBranchChanged()
            }
        }
        SceneComponentData.apply(node, patch?.components ?: CompoundTag(), syncOnly, patch?.removedDefaults ?: emptySet())
        for (child in node.children.toList()) {
            if (!child.isRemoved && child.isPersistent) reconcileSubtree(child, false, patches, deferredByMount, syncOnly)
        }
    }

    internal fun retainSourceOverrides(owner: SceneObject) {
        if (!owner.sourceReady) return
        val existing = owner.unresolvedOps.orEmpty()
        val captured = captureOps(owner, syncOnly = false, includeSelfComponents = false, includeDirectAuthoredChildren = false)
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
        val authoredByPath = HashMap<List<ScenePathSegment>, SceneObject>().apply { put(emptyList(), owner) }
        val deferredAuthored = HashSet<List<ScenePathSegment>>()
        val deferredOcc = HashMap<List<ScenePathSegment>, MutableMap<String, MutableSet<Int>>>()
        var nextIndex = 0
        try {
            while (nextIndex < pending.size) {
                val op = pending[nextIndex]
                val targetPath = op.targetPath
                when (val walk = resolveTarget(owner, targetPath, authoredByPath, deferredAuthored)) {
                    is TargetResolution.Deferred -> {
                        if (walk.mount === owner) remaining += op
                        else walk.mount.unresolvedOps = walk.mount.unresolvedOps.orEmpty() + op.replacePathPrefix(walk.mountPath, emptyList())
                        op.asChildSpec()?.let { recordDeferredAuthored(targetPath, it.name, deferredAuthored, deferredOcc) }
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
        authoredByPath: MutableMap<List<ScenePathSegment>, SceneObject>,
    ) {
        val childSpec = op.asChildSpec()
        if (childSpec != null) {
            if (childSpec.name.isBlank()) return
            val child = target.scene.resolve(SceneAddress(childSpec.id))?.takeIf { it.parent === target }
                ?: target.create(PrefabOpApplier.uniqueChildName(target, childSpec.name), childSpec.id)
            applyNodePlacement(
                node = child,
                pose = childSpec.pose?.let(::readPose) ?: TrsTransformF(),
                enabled = childSpec.enabled,
                clearPoseIfMissing = false,
            )
            val src = childSpec.prefab?.takeIf(String::isNotBlank)?.let(::SceneSource)
            if (!child.isSynthetic && child.sceneSource != src) child.setSceneSource(src)
            authoredByPath[op.targetPath + ScenePathSegment(child.name, 1)] = child
            return
        }
        when (op) {
            is PrefabOp.SetPose -> readPose(op.pose)?.let { applyNodePlacement(target, it, enabled = null, clearPoseIfMissing = false) }
            is PrefabOp.SetEnabled -> if (target.enabled != op.enabled) target.setEnabled(op.enabled)
            is PrefabOp.SetSource -> {
                val src = op.source?.takeIf(String::isNotBlank)?.let(::SceneSource)
                if (!target.isSynthetic && target.sceneSource != src) target.setSceneSource(src)
            }
            is PrefabOp.SetComponent -> {
                if (!SceneComponentData.set(target, op.id, op.component, syncOnly, replace = true) && !syncOnly && target.component(op.id) == null) {
                    target.restoreUnknown(SceneComponentData.readPrefab(op.component).data, op.id)
                }
            }
            is PrefabOp.RemoveComponent -> {
                if (!syncOnly || target.defaultComponentEntry(op.id)?.value?.let(SceneComponentData::synced) != false) target.detach(op.id)
            }
            is PrefabOp.AddNode, is PrefabOp.MountPrefab -> Unit
        }
    }

    private fun reconcileAuthoredChild(
        root: SceneObject,
        parentNode: SceneObject,
        existing: SceneObject?,
        spec: ChildSpec,
        unlinkedNodes: MutableSet<SceneObject>,
        movedNodes: MutableSet<SceneObject>,
    ): SceneObject {
        lateinit var child: SceneObject
        root.scene.mutate {
            val conflict = parentNode.children.firstOrNull { it.isPersistent && it !== existing && it.name == spec.name }
            if (conflict != null) {
                if (conflict.createdId != null) {
                    conflict.unlinkForReconciliation()
                    unlinkedNodes += conflict
                } else {
                    throw IllegalStateException("Sibling conflict on '${parentNode.name}' for '${spec.name}'")
                }
            }
            child = if (existing == null) {
                root.scene.createObject(parentNode, spec.name, spec.id).also { it.linkReconciled(parentNode, spec.name) }
            } else {
                if (existing.parent !== parentNode || existing.name != spec.name || existing in unlinkedNodes) {
                    if (existing !in unlinkedNodes) existing.unlinkForReconciliation()
                    unlinkedNodes.remove(existing)
                    existing.linkReconciled(parentNode, spec.name)
                    movedNodes += existing
                }
                existing
            }
        }
        if (child in movedNodes) {
            root.scene.mutate {
                val failures = SceneFailures()
                child.refreshActivity(failures)
                failures.throwIfAny()
            }
        }
        return child
    }

    private fun applyNodePlacement(node: SceneObject, pose: TrsTransformF?, enabled: Boolean?, clearPoseIfMissing: Boolean) {
        if (node.createdId == null) {
            if (pose != null) {
                if (!node.isRestTransformOverridden() || !pose.hasSamePoseAs(node.localTransform)) node.setRestTransformOverride(pose)
            } else if (clearPoseIfMissing && node.isRestTransformOverridden()) {
                node.setRestTransformOverride(null)
            }
        } else {
            if (pose != null) {
                if (!node.localTransform.hasSamePoseAs(pose)) node.localTransform.set(pose)
            } else if (clearPoseIfMissing && !node.localTransform.hasIdentityPose()) {
                node.localTransform.setIdentity()
            }
        }
        if (enabled != null && node.enabled != enabled) node.setEnabled(enabled)
    }

    private fun resolveTarget(
        root: SceneObject,
        path: List<ScenePathSegment>,
        authoredByPath: Map<List<ScenePathSegment>, SceneObject>,
        deferredAuthoredPaths: Set<List<ScenePathSegment>>,
    ): TargetResolution {
        var current = root
        var lastMount: SceneObject? = if (root.sceneSource != null && !root.sourceReady) root else null
        var lastMountLen = 0
        for (i in path.indices) {
            val prefix = path.subList(0, i + 1)
            val next = authoredByPath[prefix] ?: current.resolveChild(path[i])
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

    private fun allocateSegmentForParent(
        parent: SceneObject,
        name: String,
        cache: IdentityHashMap<SceneObject, MutableMap<String, MutableSet<Int>>>,
    ): ScenePathSegment {
        val usedByName = cache.getOrPut(parent) {
            HashMap<String, MutableSet<Int>>().also { map ->
                for (child in parent.children) {
                    if (child.isPersistent && child.createdId == null) {
                        child.importedOccurrence?.let { occ -> map.getOrPut(child.name) { HashSet() }.add(occ) }
                    }
                }
            }
        }
        return allocateAuthoredSegment(name, usedByName)
    }

    private fun allocateAuthoredSegment(name: String, usedByName: MutableMap<String, MutableSet<Int>>): ScenePathSegment {
        val used = usedByName.getOrPut(name) { HashSet() }
        var occ = 1
        while (!used.add(occ)) occ++
        return ScenePathSegment(name, occ)
    }

    private fun recordDeferredAuthored(
        parentPath: List<ScenePathSegment>,
        name: String,
        deferredAuthoredPaths: MutableSet<List<ScenePathSegment>>,
        deferredOcc: MutableMap<List<ScenePathSegment>, MutableMap<String, MutableSet<Int>>>,
    ) {
        deferredAuthoredPaths += parentPath + allocateAuthoredSegment(name, deferredOcc.getOrPut(parentPath) { HashMap() })
    }

    private fun filterOpForSync(op: PrefabOp, syncOnly: Boolean): PrefabOp? =
        if (syncOnly && op is PrefabOp.SetComponent && !SceneComponentData.syncedEntry(op.component)) null else op

    private fun unlinkSurvivorsUnderPrunedAncestors(
        node: SceneObject,
        incomingIds: Set<UUID>,
        unlinkedNodes: MutableSet<SceneObject>,
        ancestorPruned: Boolean,
    ) {
        for (child in node.children.toList()) {
            if (!child.isPersistent) continue
            val id = child.createdId
            val childPruned = ancestorPruned || (id != null && id !in incomingIds)
            if (ancestorPruned && id != null && id in incomingIds) {
                child.unlinkForReconciliation()
                unlinkedNodes += child
                unlinkSurvivorsUnderPrunedAncestors(child, incomingIds, unlinkedNodes, ancestorPruned = false)
            } else {
                unlinkSurvivorsUnderPrunedAncestors(child, incomingIds, unlinkedNodes, childPruned)
            }
        }
    }

    private fun prune(node: SceneObject, incomingIds: Set<UUID>, failures: SceneFailures) {
        for (child in node.children.toList()) {
            if (!child.isPersistent) continue
            if (child.createdId != null && child.createdId !in incomingIds) child.removeInternal(failures)
            else prune(child, incomingIds, failures)
        }
    }

    private fun warnDropped(ownerName: String, droppedPaths: List<String>) {
        if (droppedPaths.isEmpty()) return
        HollowEngine.LOGGER.warn(
            "Dropping {} unresolved override(s) under '{}': target node(s) no longer exist [{}]",
            droppedPaths.size, ownerName, droppedPaths.joinToString(", "),
        )
    }

    internal fun formatOverridePath(path: List<ScenePathSegment>): String =
        path.joinToString("/") { seg -> if (seg.occurrence == 1) seg.name else "${seg.name}#${seg.occurrence}" }

    fun writePose(transform: TrsTransformF): CompoundTag = NBTFormat.serialize(SceneTransformSerializer, transform) as CompoundTag

    fun readPose(tag: CompoundTag, destination: TrsTransformF = TrsTransformF()): TrsTransformF? =
        runCatching { NBTFormat.deserialize(SceneTransformSerializer, tag) }.getOrNull()?.copyValidatedPoseTo(destination)
}
