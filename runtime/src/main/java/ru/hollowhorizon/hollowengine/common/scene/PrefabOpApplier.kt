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
        val scratch = EvaluatedNode(inheritedComponents = holder.defaultComponents?.keys.orEmpty())
        seedImportedChildren(holder, scratch)
        val diagnostics = PrefabEvaluator.applyOverlayOps(scratch, ops, holder.name, holder.scene.context.side)
        for (diag in diagnostics) {
            HollowEngine.LOGGER.warn("{}", diag.message)
        }
        applyOverlayToScene(holder, scratch, selfRoot = holder.enclosingSourceRoot())
    }

    /** A source swap recreates imported children but leaves authored siblings in place. */
    fun restoreSourceOverrides(root: SceneObject, mount: SceneObject, prefab: ScenePrefab) {
        val path = PrefabOpEditor.relativePath(root, mount)
        val overrides = prefab.ops.filter { op ->
            if (!op.affectsSubtree(path)) return@filter false
            val child = op.targetPath.getOrNull(path.size)
            if (child == null) op is PrefabOp.SetComponent || op is PrefabOp.RemoveComponent
            else mount.child(child)?.isImported != false
        }
        if (overrides.isEmpty()) return
        root.scene.loadComponents {
            val ops = if (prefab.ownerType == PrefabOwner.SCENE) overrides.map { it.forSceneOwner() } else overrides
            PrefabOverrides.applyForEditor(root, ops, basePending = false, diagnostics = mutableListOf())
        }
    }

    /** Mounts a [ScenePrefab] for IDE authoring: `base` as inherited defaults, [prefab.ops] as authored edits. */
    fun mountForEditing(owner: SceneObject, prefab: ScenePrefab): List<PrefabDiagnostic> {
        val diagnostics = ArrayList<PrefabDiagnostic>()
        owner.scene.loadComponents { mountForEditing(owner, prefab, diagnostics) }
        return diagnostics + ComponentHierarchy.diagnostics(owner)
    }

    private fun mountForEditing(owner: SceneObject, prefab: ScenePrefab, diagnostics: MutableList<PrefabDiagnostic>) {
        val baseId = prefab.base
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
        val ops = if (prefab.ownerType == PrefabOwner.SCENE) prefab.ops.map { it.forSceneOwner() } else prefab.ops
        PrefabOverrides.applyForEditor(owner, ops, basePending, diagnostics)
    }

    private fun seedImportedChildren(sceneNode: SceneObject, evalNode: EvaluatedNode) {
        for (child in sceneNode.children) {
            if (!child.isImported) continue
            val next = EvaluatedNode(
                source = child.defaultSceneSource?.location,
                inheritedComponents = child.defaultComponents?.keys.orEmpty(),
            )
            evalNode.children[child.name] = next
            if (child.sceneSource == null) seedImportedChildren(child, next)
        }
    }

    private fun applyOverlayToScene(target: SceneObject, node: EvaluatedNode, selfRoot: SceneObject) {
        for (removedId in node.removedComponents) {
            target.removeDefaultComponent(removedId)
        }
        for (id in node.removedSceneComponents) target.requireSceneOwner().removeDefaultComponent(id)
        for ((id, rawTag) in node.sceneComponents) {
            target.requireSceneOwner().setDefaultComponent(id) { SceneComponentData.readPrefabResolvingSelf(rawTag, selfRoot) }
        }
        for ((id, rawTag) in node.components) {
            target.setDefaultComponent(id) { SceneComponentData.readPrefabResolvingSelf(rawTag, selfRoot) }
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

    fun mountScene(scene: Scene, evaluated: EvaluatedPrefab) {
        val mount = scene.prefabMount
        val staleNodes = mount.imported.toMutableSet()
        val staleComponents = mount.defaults.toMutableSet()
        for ((name, child) in evaluated.root.children) {
            val root = scene.children.find { it.name == name } ?: scene.create(name)
            mountNode(root, child, null, mount, staleNodes, staleComponents)
        }
        for ((id, tag) in evaluated.root.sceneComponents) {
            if (scene.setDefaultComponent(id) { SceneComponentData.readSceneComponent(tag, scene) }) {
                val ref = SceneComponentRef(scene, id)
                staleComponents.remove(ref)
                mount.defaults.add(ref)
            }
        }
        for (old in staleNodes) if (!old.isRemoved) old.remove()
        mount.imported.removeAll(staleNodes)
        for ((owner, id) in staleComponents) if (!owner.isRemoved) owner.removeDefaultComponent(id)
        mount.defaults.removeAll(staleComponents)
        mount.definitions = evaluated.definitions
        mount.resolvedDependencies = evaluated.dependencies
        mount.sourceReady = !evaluated.pending
    }

    private fun mountNode(
        target: SceneObject, node: EvaluatedNode, selfRoot: SceneObject?, mount: SceneSourceMount,
        staleNodes: MutableSet<SceneObject>, staleComponents: MutableSet<SceneComponentRef<ComponentOwner>>,
    ) {
        if (target !== selfRoot) {
            staleNodes.remove(target)
            mount.imported.add(target)
            val pose = node.pose?.let(SceneTransformSerializer::readPose)
            target.applySourcePose(pose ?: IDENTITY_TRANSFORM)
            target.enabled = node.enabled ?: true

            target.setDefaultSceneSource(node.source?.let(::SceneSource), node.mountedOps.takeIf { it.isNotEmpty() }?.toList())
        }

        for ((name, childEval) in node.children) {
            val child = target.child(name)?.takeIf { it.isImported } ?: target.importChild(name)
            mountNode(child, childEval, selfRoot, mount, staleNodes, staleComponents)
        }

        fun mountComponent(owner: ComponentOwner, id: UUID, rawTag: CompoundTag) {
            val definition = ComponentDefinition {
                if (selfRoot == null) SceneComponentData.readSceneComponent(rawTag, target.scene)
                else SceneComponentData.readPrefabResolvingSelf(rawTag, selfRoot)
            }
            if (!owner.setDefaultComponent(id, definition)) return
            val ref = SceneComponentRef(owner, id)
            staleComponents.remove(ref)
            mount.defaults.add(ref)
        }
        for ((id, tag) in node.components) mountComponent(target, id, tag)
        for ((id, tag) in node.sceneComponents) mountComponent(target.requireSceneOwner(), id, tag)
    }
}
