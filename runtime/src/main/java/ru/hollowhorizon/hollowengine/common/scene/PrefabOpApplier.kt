package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.HollowEngine
import java.util.UUID

/** Applies [EvaluatedPrefab] results and editor-authored [PrefabOp] lists onto live [SceneObject] subtrees. */
internal object PrefabOpApplier {
    fun mount(owner: SceneObject, evaluated: EvaluatedPrefab) {
        for (diag in evaluated.diagnostics) {
            HollowEngine.LOGGER.warn("{}", diag.message)
        }
        owner.sourceMount?.definitions = evaluated.definitions
        owner.resolvedDependencies = evaluated.dependencies
        owner.sourceReady = !evaluated.pending
        mountNode(owner, evaluated.root, applyPlacement = false, selfRoot = owner)
        if (owner.sourceReady) {
            if (!owner.isSceneSourceOverridden) owner.pendingSourceOps?.let { ops -> applyDefaultOps(owner, ops) }
            SceneTreeData.applyDeferredOverrides(owner, owner.deferredSyncOnly)
            owner.deferredSyncOnly = false
        }
    }

    /** Applies relative operations to children of a nested prefab source. */
    fun applyDefaultOps(holder: SceneObject, ops: List<PrefabOp>) {
        if (ops.isEmpty() || holder.isRemoved || holder.scene.isClosed) return
        val scratch = EvaluatedNode()
        seedImportedChildren(holder, scratch)
        val diagnostics = PrefabEvaluator.applyOverlayOps(scratch, ops, holder.name, holder.scene.context.side)
        for (diag in diagnostics) {
            HollowEngine.LOGGER.warn("{}", diag.message)
        }
        applyOverlayToScene(holder, scratch, selfRoot = holder.enclosingSourceRoot())
    }

    fun readComponentResolvingSelf(rawTag: CompoundTag, selfRoot: SceneObject): SceneComponentData.Value? {
        val tag = (rawTag.get("data") as? CompoundTag)?.let {
            rawTag.copy().also { copy ->
                SceneAddressRewriter.remapSelfAddresses(copy.getCompound("data"), selfRoot.address, emptyMap())
            }
        } ?: rawTag
        return runCatching { SceneComponentData.readPrefab(tag, copyPayload = tag === rawTag) }.getOrNull()
    }

    /** Mounts a [ScenePrefab] for IDE authoring: `base` as inherited defaults, [prefab.ops] as authored edits. */
    fun mountForEditing(owner: SceneObject, prefab: ScenePrefab): List<PrefabDiagnostic> {
        val baseId = prefab.base
        val diagnostics = ArrayList<PrefabDiagnostic>()
        var basePending = false
        if (!baseId.isNullOrBlank()) {
            val parsed = ScenePrefabs.parse(baseId)
            val evalBase = parsed?.let { ScenePrefabs.evaluate(it, side = owner.scene.context.side) }
            if (evalBase == null) {
                diagnostics += PrefabDiagnostic(
                    "<editor>",
                    -1,
                    null,
                    PrefabDiagnosticKind.MISSING_BASE,
                    "Missing base prefab '$baseId'",
                )
            } else {
                basePending = evalBase.pending
                diagnostics += evalBase.diagnostics
                owner.setMountSource(SceneSource(baseId))
                mount(owner, evalBase)
            }
        }
        diagnostics += applyAuthoredOpsForEditor(owner, prefab, deferMissing = basePending)
        return diagnostics
    }

    fun applyAuthoredOpsForEditor(
        owner: SceneObject,
        prefab: ScenePrefab,
        deferMissing: Boolean = false,
    ): List<PrefabDiagnostic> {
        val diagnostics = ArrayList<PrefabDiagnostic>()
        val createdByPath = HashMap<List<ScenePathSegment>, SceneObject>()
        for ((index, op) in prefab.ops.withIndex()) {
            when (op) {
                is PrefabOp.AddNode -> {
                    val parent = resolveOrReport(owner, op.parent, op, index, createdByPath, deferMissing, diagnostics, "Missing parent ${op.parent}")
                        ?: continue
                    val child = parent.children.firstOrNull { it.createdId == op.id }
                        ?: parent.create(uniqueChildName(parent, op.name), op.id)
                    op.pose?.let { SceneTreeData.readPose(it)?.let(child.persistedTransform::set) }
                    child.persistedEnabled = op.enabled
                    op.source?.let { child.setSceneSource(SceneSource(it)) }
                    createdByPath[op.parent + ScenePathSegment(child.name, 1)] = child
                }

                is PrefabOp.SetPose -> {
                    val target = resolveOrReport(owner, op.path, op, index, createdByPath, deferMissing, diagnostics) ?: continue
                    val pose = SceneTreeData.readPose(op.pose) ?: continue
                    target.persistedTransform.set(pose)
                }

                is PrefabOp.SetEnabled -> {
                    val target = resolveOrReport(owner, op.path, op, index, createdByPath, deferMissing, diagnostics) ?: continue
                    target.persistedEnabled = op.enabled
                }

                is PrefabOp.SetComponent -> {
                    val target = resolveOrReport(owner, op.path, op, index, createdByPath, deferMissing, diagnostics) ?: continue
                    val remapped = op.component.copy()
                    (remapped.get("data") as? CompoundTag)?.let { data ->
                        val childIds = createdByPath.mapNotNull { (p, node) -> node.createdId?.let { p to it } }.toMap()
                        SceneAddressRewriter.remapSelfAddresses(data, owner.address, childIds)
                    }
                    val value = runCatching { SceneComponentData.readPrefab(remapped, copyPayload = false) }.getOrNull() ?: continue
                    if (target.accepts(value.data)) SceneComponentData.put(target, op.id, value)
                }

                is PrefabOp.RemoveComponent -> {
                    val target = resolveOrReport(owner, op.path, op, index, createdByPath, deferMissing, diagnostics) ?: continue
                    if (!target.detach(op.id) && !isAwaitingPendingSource(owner, op.path, createdByPath, deferMissing)) {
                        diagnostics += PrefabDiagnostic(
                            "<editor>",
                            index,
                            op,
                            PrefabDiagnosticKind.MISSING_COMPONENT,
                            "Missing component ${op.id}",
                        )
                    }
                }

                is PrefabOp.SetSource -> {
                    val target = resolveOrReport(owner, op.path, op, index, createdByPath, deferMissing, diagnostics) ?: continue
                    val nextSource = op.source?.takeIf(String::isNotBlank)?.let(::SceneSource)
                    if (!target.isSynthetic && (nextSource == null || nextSource == target.sceneSource || !target.hasSourceCycle(nextSource))) {
                        target.setSceneSourceOverride(nextSource)
                    }
                }
            }
        }
        return diagnostics
    }

    fun uniqueChildName(parent: SceneObject, preferred: String, persistent: Boolean = true): String {
        val names = parent.children.filter { it.isPersistent == persistent }.mapTo(HashSet()) { it.name }
        if (preferred !in names) return preferred
        var suffix = 2
        while ("$preferred ($suffix)" in names) suffix++
        return "$preferred ($suffix)"
    }

    private fun seedImportedChildren(sceneNode: SceneObject, evalNode: EvaluatedNode) {
        for (child in sceneNode.children) {
            if (!child.isPersistent || child.createdId != null) continue
            val occ = child.importedOccurrence ?: continue
            val seg = ScenePathSegment(child.name, occ)
            val next = EvaluatedNode(source = child.defaultSceneSource?.location)
            for ((cid, comp) in child.persistedComponents()) {
                SceneComponentData.encode(comp, child.persistedComponentEnabled(cid), syncOnly = false)?.let {
                    next.components[cid] = it
                }
            }
            evalNode.children[seg] = next
            if (child.sceneSource == null) seedImportedChildren(child, next)
        }
    }

    private fun applyOverlayToScene(target: SceneObject, node: EvaluatedNode, selfRoot: SceneObject) {
        for (removedId in node.removedComponents) {
            target.removeDefaultComponent(removedId)
        }
        for ((id, rawTag) in node.components) {
            val value = readComponentResolvingSelf(rawTag, selfRoot) ?: continue
            if (!SceneComponentData.isUnknown(value.data) && !target.accepts(value.data)) continue
            if (target.defaultComponentEntry(id)?.let { it.value == value.data && it.enabled == value.enabled } != true) {
                target.setDefaultComponent(id, value.data, value.enabled)
            }
        }
        for ((segment, childEval) in node.children) {
            val child = target.importedChild(segment) ?: target.importModelChild(segment)
            childEval.authoredId?.let { child.authoredId = it }
            childEval.pose?.let { SceneTreeData.readPose(it)?.let(child::setPrefabTransform) }
            childEval.enabled?.let(child::setDefaultEnabled)
            val nextSource = childEval.source?.let(::SceneSource)
            val nextOps = childEval.mountedOps.takeIf { it.isNotEmpty() }?.toList()
            if (nextSource != child.defaultSceneSource || nextOps != null) {
                child.setDefaultSceneSource(nextSource, nextOps, reload = nextOps != null)
            }
            applyOverlayToScene(child, childEval, selfRoot)
        }
    }

    private fun mountNode(target: SceneObject, node: EvaluatedNode, applyPlacement: Boolean, selfRoot: SceneObject) {
        if (applyPlacement) {
            target.authoredId = node.authoredId
            if (target.createdId == null) {
                val pose = node.pose?.let { SceneTreeData.readPose(it) }
                if (pose != null || target.prefabTransform != null) {
                    target.setPrefabTransform(pose)
                }
            }
            target.setDefaultEnabled(node.enabled ?: true)

            target.setDefaultSceneSource(node.source?.let(::SceneSource), node.mountedOps.takeIf { it.isNotEmpty() }?.toList())
        }

        val retainedChildren = LinkedHashSet<SceneObject>()
        for ((segment, childEval) in node.children) {
            val child = target.importedChild(segment) ?: target.importModelChild(segment)
            mountNode(child, childEval, applyPlacement = true, selfRoot = selfRoot)
            retainedChildren += child
        }
        val previousChildren = if (applyPlacement) target.enclosingImportedChildren else target.sourceImportedChildren
        previousChildren?.toList()?.forEach { oldChild ->
            if (oldChild !in retainedChildren && !oldChild.isRemoved) oldChild.remove()
        }
        val storedChildren = retainedChildren.takeIf { it.isNotEmpty() }
        if (applyPlacement) target.enclosingImportedChildren = storedChildren
        else target.sourceImportedChildren = storedChildren

        val retainedDefaults = LinkedHashSet<UUID>()
        for ((id, rawTag) in node.components) {
            val value = readComponentResolvingSelf(rawTag, selfRoot) ?: continue
            if (!SceneComponentData.isUnknown(value.data) && !target.accepts(value.data)) continue
            target.setDefaultComponent(id, value.data, value.enabled)
            retainedDefaults += id
        }
        val previousDefaults = if (applyPlacement) target.enclosingDefaultComponents else target.sourceDefaultComponents
        previousDefaults?.toList()?.forEach { oldId ->
            if (oldId !in retainedDefaults) target.removeDefaultComponent(oldId)
        }
        val storedDefaults = retainedDefaults.takeIf { it.isNotEmpty() }
        if (applyPlacement) target.enclosingDefaultComponents = storedDefaults
        else target.sourceDefaultComponents = storedDefaults
    }

    private fun resolveOrReport(
        owner: SceneObject,
        path: List<ScenePathSegment>,
        op: PrefabOp,
        index: Int,
        createdByPath: Map<List<ScenePathSegment>, SceneObject>,
        deferMissing: Boolean,
        diagnostics: MutableList<PrefabDiagnostic>,
        message: String = "Missing node $path",
    ): SceneObject? {
        val node = resolveNode(owner, path, createdByPath)
        if (node == null && !isAwaitingPendingSource(owner, path, createdByPath, deferMissing)) {
            diagnostics += PrefabDiagnostic("<editor>", index, op, PrefabDiagnosticKind.MISSING_TARGET_NODE, message)
        }
        return node
    }

    private fun isAwaitingPendingSource(
        owner: SceneObject,
        path: List<ScenePathSegment>,
        createdByPath: Map<List<ScenePathSegment>, SceneObject>,
        deferMissing: Boolean,
    ): Boolean {
        if (deferMissing) return true
        var current: SceneObject = owner
        for (len in 1..path.size) {
            val prefix = path.subList(0, len)
            val next = createdByPath[prefix] ?: current.resolveRelative(listOf(path[len - 1])) ?: return false
            if (next.sceneSource != null && !next.sourceReady) return true
            current = next
        }
        return false
    }

    private fun resolveNode(
        owner: SceneObject,
        path: List<ScenePathSegment>,
        createdByPath: Map<List<ScenePathSegment>, SceneObject>,
    ): SceneObject? {
        if (path.isEmpty()) return owner
        return createdByPath[path] ?: owner.resolveRelative(path)
    }
}
