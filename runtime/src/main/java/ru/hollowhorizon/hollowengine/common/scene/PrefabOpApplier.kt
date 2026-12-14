package ru.hollowhorizon.hollowengine.common.scene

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
            if (owner.unresolvedOps == null) owner.deferredSyncOnly = false
        }
    }

    /** Applies relative operations to children of a nested prefab source. */
    private fun applyDefaultOps(holder: SceneObject, ops: List<PrefabOp>) {
        if (ops.isEmpty() || holder.isRemoved || holder.scene.isClosed) return
        val scratch = EvaluatedNode()
        seedImportedChildren(holder, scratch)
        val diagnostics = PrefabEvaluator.applyOverlayOps(scratch, ops, holder.name, holder.scene.context.side)
        for (diag in diagnostics) {
            HollowEngine.LOGGER.warn("{}", diag.message)
        }
        applyOverlayToScene(holder, scratch, selfRoot = holder.enclosingSourceRoot())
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
        PrefabOverrides.applyForEditor(owner, prefab.ops, basePending, diagnostics)
        return diagnostics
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
            val value = SceneComponentData.readPrefabResolvingSelf(rawTag, selfRoot) ?: continue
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
            val value = SceneComponentData.readPrefabResolvingSelf(rawTag, selfRoot) ?: continue
            if (!SceneComponentData.isUnknown(value.data) && !target.accepts(value.data)) continue
            target.setDefaultComponent(id, value.data, value.enabled)
            val ref = SceneComponentRef(target, id)
            staleComponents.remove(ref)
            mount.defaults.add(ref)
        }
    }
}
