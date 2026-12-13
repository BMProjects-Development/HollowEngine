package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.HollowEngine

/** Applies [EvaluatedPrefab] results and editor-authored [PrefabOp] lists onto live [SceneObject] subtrees. */
internal object PrefabOpApplier {
    fun mount(owner: SceneObject, evaluated: EvaluatedPrefab) {
        for (diag in evaluated.diagnostics) {
            HollowEngine.LOGGER.warn("{}", diag.message)
        }
        val mount = owner.mount()
        mount.definitions = evaluated.definitions
        owner.resolvedDependencies = evaluated.dependencies
        owner.sourceReady = !evaluated.pending
        val staleNodes = mount.imported.toMutableSet()
        val staleComponents = mount.defaults.toMutableSet()
        mountNode(owner, evaluated.root, owner, mount, staleNodes, staleComponents)
        for (old in staleNodes) if (!old.isRemoved) old.remove()
        mount.imported.removeAll(staleNodes)
        for ((target, id) in staleComponents) {
            if (!target.isRemoved) target.removeDefaultComponent(id)
        }
        mount.defaults.removeAll(staleComponents)
        if (owner.sourceReady) {
            if (!owner.isSceneSourceOverridden) owner.pendingSourceOps?.let { ops -> applyDefaultOps(owner, ops) }
            PrefabOverrides.applyDeferredOverrides(owner, owner.deferredSyncOnly)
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
                SceneAddressRewriter.remapSelfAddresses(copy.getCompound("data"), selfRoot.address)
            }
        } ?: rawTag
        return runCatching {
            SceneComponentData.readPrefab(tag, copyPayload = tag === rawTag, side = selfRoot.scene.context.side)
        }.getOrNull()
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
        for ((index, op) in prefab.ops.withIndex()) {
            when (op) {
                is PrefabOp.AddNode -> {
                    val parent = resolveOrReport(owner, op.parent, op, index, deferMissing, diagnostics, "Missing parent ${op.parent}")
                        ?: continue
                    val child = parent.child(op.name)?.takeUnless { it.isImported }
                        ?: parent.create(uniqueChildName(parent, op.name))
                    op.pose?.let { SceneTransformSerializer.readPose(it)?.let(child.localTransform::set) }
                    child.enabled = op.enabled
                    op.source?.let { child.setSceneSource(SceneSource(it)) }
                }

                is PrefabOp.SetPose -> {
                    val target = resolveOrReport(owner, op.path, op, index, deferMissing, diagnostics) ?: continue
                    val pose = SceneTransformSerializer.readPose(op.pose) ?: continue
                    target.localTransform.set(pose)
                }

                is PrefabOp.SetEnabled -> {
                    val target = resolveOrReport(owner, op.path, op, index, deferMissing, diagnostics) ?: continue
                    target.enabled = op.enabled
                }

                is PrefabOp.SetComponent -> {
                    val target = resolveOrReport(owner, op.path, op, index, deferMissing, diagnostics) ?: continue
                    val remapped = op.component.copy()
                    (remapped.get("data") as? CompoundTag)?.let { data ->
                        SceneAddressRewriter.remapSelfAddresses(data, owner.address)
                    }
                    val value = runCatching {
                        SceneComponentData.readPrefab(remapped, copyPayload = false, side = target.scene.context.side)
                    }.getOrNull() ?: continue
                    if (target.accepts(value.data)) SceneComponentData.put(target, op.id, value)
                }

                is PrefabOp.RemoveComponent -> {
                    val target = resolveOrReport(owner, op.path, op, index, deferMissing, diagnostics) ?: continue
                    if (!target.detach(op.id) && !isAwaitingPendingSource(owner, op.path, deferMissing)) {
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
                    val target = resolveOrReport(owner, op.path, op, index, deferMissing, diagnostics) ?: continue
                    val nextSource = op.source?.takeIf(String::isNotBlank)?.let(::SceneSource)
                    if (!target.isSynthetic && (nextSource == null || nextSource == target.sceneSource || !target.hasSourceCycle(nextSource))) {
                        target.setSceneSourceOverride(nextSource)
                    }
                }
            }
        }
        return diagnostics
    }

    fun uniqueChildName(parent: SceneObject, preferred: String): String {
        val names = parent.children.mapTo(HashSet()) { it.name }
        if (preferred !in names) return preferred
        var suffix = 2
        while ("$preferred ($suffix)" in names) suffix++
        return "$preferred ($suffix)"
    }

    private fun seedImportedChildren(sceneNode: SceneObject, evalNode: EvaluatedNode) {
        for (child in sceneNode.children) {
            if (!child.isImported) continue
            val next = EvaluatedNode(source = child.defaultSceneSource?.location)
            for ((cid, comp) in child.components) {
                SceneComponentData.encode(comp, child.componentEnabled(cid), syncOnly = false)?.let {
                    next.components[cid] = it
                }
            }
            evalNode.children[child.name] = next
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
            if (target.defaultComponentEntry(id)?.let { sameComponentConfig(it.value, value.data) && it.enabled == value.enabled } != true) {
                target.setDefaultComponent(id, value.data, value.enabled)
            }
        }
        for ((name, childEval) in node.children) {
            val child = target.child(name)?.takeIf { it.isImported } ?: target.importChild(name)
            childEval.pose?.let { SceneTransformSerializer.readPose(it)?.let(child.localTransform::set) }
            childEval.enabled?.let { child.enabled = it }
            val nextSource = childEval.source?.let(::SceneSource)
            val nextOps = childEval.mountedOps.takeIf { it.isNotEmpty() }?.toList()
            if (nextSource != child.defaultSceneSource || nextOps != null) {
                child.setDefaultSceneSource(nextSource, nextOps, reload = nextOps != null)
            }
            applyOverlayToScene(child, childEval, selfRoot)
        }
    }

    private fun mountNode(
        target: SceneObject, node: EvaluatedNode, selfRoot: SceneObject, mount: SceneSourceMount,
        staleNodes: MutableSet<SceneObject>, staleComponents: MutableSet<SceneComponentRef<SceneObject>>,
    ) {
        if (target !== selfRoot) {
            staleNodes.remove(target)
            mount.imported.add(target)
            val pose = node.pose?.let(SceneTransformSerializer::readPose)
            if (pose != null) target.localTransform.set(pose) else target.localTransform.setIdentity()
            target.enabled = node.enabled ?: true

            target.setDefaultSceneSource(node.source?.let(::SceneSource), node.mountedOps.takeIf { it.isNotEmpty() }?.toList())
        }

        for ((name, childEval) in node.children) {
            val child = target.child(name)?.takeIf { it.isImported } ?: target.importChild(name)
            mountNode(child, childEval, selfRoot, mount, staleNodes, staleComponents)
        }

        for ((id, rawTag) in node.components) {
            val value = readComponentResolvingSelf(rawTag, selfRoot) ?: continue
            if (!SceneComponentData.isUnknown(value.data) && !target.accepts(value.data)) continue
            target.setDefaultComponent(id, value.data, value.enabled)
            val ref = SceneComponentRef(target, id)
            staleComponents.remove(ref)
            mount.defaults.add(ref)
        }
    }

    private fun resolveOrReport(
        owner: SceneObject,
        path: List<String>,
        op: PrefabOp,
        index: Int,
        deferMissing: Boolean,
        diagnostics: MutableList<PrefabDiagnostic>,
        message: String = "Missing node $path",
    ): SceneObject? {
        val node = owner.resolveRelative(path)
        if (node == null && !isAwaitingPendingSource(owner, path, deferMissing)) {
            diagnostics += PrefabDiagnostic("<editor>", index, op, PrefabDiagnosticKind.MISSING_TARGET_NODE, message)
        }
        return node
    }

    private fun isAwaitingPendingSource(
        owner: SceneObject,
        path: List<String>,
        deferMissing: Boolean,
    ): Boolean {
        if (deferMissing) return true
        var current: SceneObject = owner
        for (segment in path) {
            val next = current.child(segment) ?: return false
            if (next.sceneSource != null && !next.sourceReady) return true
            current = next
        }
        return false
    }
}
