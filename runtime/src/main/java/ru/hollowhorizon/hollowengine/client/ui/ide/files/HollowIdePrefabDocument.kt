package ru.hollowhorizon.hollowengine.client.ui.ide.files

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ru.hollowhorizon.hollowengine.client.history.*
import ru.hollowhorizon.hollowengine.client.models.internal.rig.GeneratedComponent
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.ui.ChangeChannels
import ru.hollowhorizon.hollowengine.client.ui.ide.files.SceneChange.*
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDocument
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.UiContentHost
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.io.ByteArrayOutputStream
import java.util.*

private object PrefabEditorContext : SceneContext, UiContentHost {
    override val side = LogicalSide.CLIENT
    override val runsLifecycles = false
    override val mountsSources = true

    init {
        ClientModelMount.ensureClientImporterProvider()
    }
}

internal class HollowIdePrefabDocument(
    bytes: ByteArray,
    private val context: SceneContext = PrefabEditorContext,
) : HollowIdeFileDocument, UndoOwner {
    private var scene = Scene(context)
    var root = scene.create("prefab")
        private set
    private var saved = ScenePrefab.empty()
    var prefab: ScenePrefab = saved
        private set(value) {
            field = value
            isModified = value != saved
        }
    var diagnostics by mutableStateOf<List<PrefabDiagnostic>>(emptyList())
        private set
    var error: String? = null
        private set
    private var original = bytes.copyOf()
    private var reloadingBase = false
    private var batchDepth = 0
    private var diagnosticsPending = false
    private var editorState: Any? = null
    internal val existingEditorState: Any? get() = editorState

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> editorState(create: () -> T): T = (editorState as? T) ?: create().also { editorState = it }

    override val history = UndoHistory()
    private val changes = ChangeChannels(SceneChange.entries)
    val revision get() = changes.observe()
    val targetsRevision get() = changes.observe(HIERARCHY, COMPONENTS, SOURCE)
    val treeRevision get() = changes.observe(HIERARCHY, COMPONENTS, SOURCE, ACTIVITY)
    val configurationRevision get() = changes.observe(HIERARCHY, COMPONENTS, SOURCE, ACTIVITY, PROPERTIES)

    override val readOnly: Boolean get() = error != null
    override var isModified by mutableStateOf(false)
        private set

    init {
        root.customSourceReloader = ::reloadFromBase
        load(bytes)
    }

    fun edit(edit: SceneEdit, mergeKey: String? = null, recorded: Boolean = true): Boolean {
        if (readOnly || edit == edit.inverse()) return false
        root.resolveEditOwner(edit.target) ?: return false
        if (edit is SceneEdit.Move) {
            root.resolveEditTarget(edit.after) ?: return false
        }
        val previousPrefab = prefab
        val precomputed = PrefabOpEditor.applySceneEdit(previousPrefab, root, edit)
        val structuralBefore =
            edit is SceneEdit.Rename || edit is SceneEdit.Move || (edit is SceneEdit.Branch && edit.after == null)
        if (!apply(edit)) return false
        val canonical = edit.withResult(root, syncOnly = false)
        val nextPrefab = if (structuralBefore || canonical == edit) precomputed
        else PrefabOpEditor.applySceneEdit(previousPrefab, root, canonical)
        commitPrefab(nextPrefab, canonical is SceneEdit.Pose)
        if (recorded) history.record(
            PrefabEditStep(
                SceneEditStep(this, UndoLabel.EDIT, canonical, ::apply),
                previousPrefab,
                nextPrefab,
            ),
            mergeKey,
        )
        return true
    }

    internal inline fun <T> batch(action: () -> T): T {
        batchDepth++
        return try {
            action()
        } finally {
            batchDepth--
            if (batchDepth == 0 && diagnosticsPending && !readOnly) refreshDiagnostics()
        }
    }

    fun setPose(node: SceneObject, pose: TrsTransformF): Boolean {
        if (readOnly || !belongsToRoot(node)) return false
        val path = PrefabOpEditor.relativePath(root, node)
        val validated = pose.copyValidatedPoseTo(TrsTransformF()) ?: return false
        node.applyAuthoredPose(validated)
        commitDirectOp(PrefabOpEditor.setPose(prefab, path, validated), TRANSFORM)
        return true
    }

    fun setComponent(node: ComponentOwner, id: UUID, value: Any, enabled: Boolean = true): Boolean {
        if (readOnly || !belongsToRoot(node)) return false
        if (node.attachmentProblem(value, local = false, replacing = id) != null) return false
        val encoded = SceneComponentData.encode(value, enabled, syncOnly = false) ?: return false
        val change = when {
            node.component(id) == null -> arrayOf(COMPONENTS)
            node.componentEnabled(id) != enabled -> arrayOf(PROPERTIES, ACTIVITY)
            else -> arrayOf(PROPERTIES)
        }
        val wrapped = SceneComponentData.Value(value, enabled)
        SceneComponentData.validatePrefab(node, id, wrapped)
        SceneComponentData.put(node, id, wrapped)
        commitDirectOp(PrefabOpEditor.setComponent(prefab, ownerPath(node), id, encoded, node is Scene), *change)
        return true
    }

    fun removeComponent(node: ComponentOwner, id: UUID): Boolean {
        if (readOnly || !belongsToRoot(node)) return false
        val nextPrefab = PrefabOpEditor.removeComponent(prefab, node, ownerPath(node), id)
        if (!node.detach(id)) return false
        commitDirectOp(nextPrefab, COMPONENTS)
        return true
    }

    fun addNode(
        parent: SceneObject,
        name: String,
        pose: TrsTransformF? = null,
        enabled: Boolean = true,
    ): SceneObject {
        check(!readOnly && belongsToRoot(parent)) { "Invalid prefab parent" }
        val parentPath = PrefabOpEditor.relativePath(root, parent)
        val created = parent.create(name)
        pose?.let(created.localTransform::set)
        if (!enabled) created.enabled = false
        commitDirectOp(PrefabOpEditor.addNode(prefab, parentPath, name, pose, enabled), HIERARCHY)
        return created
    }

    fun moveNode(node: SceneObject, newParent: SceneObject): Boolean {
        if (readOnly || !belongsToRoot(node) || !belongsToRoot(newParent) || node === root || node.isImported) {
            return false
        }
        if (node.parent === newParent) return false
        var ancestor: SceneObject? = newParent
        while (ancestor != null) {
            if (ancestor === node) return false
            ancestor = ancestor.parent
        }
        if (newParent.children.any { it !== node && it.name == node.name }) return false
        if (ComponentHierarchy.placementProblem(node, newParent) != null) return false
        val oldPath = PrefabOpEditor.relativePath(root, node)
        val newParentPath = PrefabOpEditor.relativePath(root, newParent)
        node.reparent(newParent)
        commitDirectOp(PrefabOpEditor.moveNode(prefab, oldPath, newParentPath, node.name), HIERARCHY)
        return true
    }

    fun removeNode(node: SceneObject): Boolean {
        if (readOnly || !belongsToRoot(node) || node === root || node.isImported) return false
        val path = PrefabOpEditor.relativePath(root, node)
        val nextPrefab = PrefabOpEditor.removeNode(prefab, path)
        node.remove()
        commitDirectOp(nextPrefab, HIERARCHY)
        return true
    }

    private fun belongsToRoot(owner: ComponentOwner) = owner === scene || owner is SceneObject && belongsToRoot(owner)

    private fun ownerPath(owner: ComponentOwner) =
        if (owner is SceneObject) PrefabOpEditor.relativePath(root, owner) else emptyList()

    private fun belongsToRoot(node: SceneObject): Boolean {
        if (node.isRemoved || node.scene.isClosed) return false
        var current: SceneObject? = node
        while (current != null) {
            if (current === root) return true
            current = current.parent
        }
        return false
    }

    private fun commitDirectOp(nextPrefab: ScenePrefab, vararg channels: SceneChange) {
        commitPrefab(nextPrefab, channels.singleOrNull() == TRANSFORM)
        changes.mark(*channels)
    }

    private fun commitPrefab(next: ScenePrefab, poseOnly: Boolean) {
        val previous = prefab
        prefab = next
        if (poseOnly && previous.ops.size == next.ops.size) {
            val before = previous.ops.lastOrNull() as? PrefabOp.SetPose
            val after = next.ops.lastOrNull() as? PrefabOp.SetPose
            if (before != null && before.path == after?.path && diagnostics.none { it.op == before }) return
        }
        if (batchDepth == 0) refreshDiagnostics() else diagnosticsPending = true
    }

    var placementIssue by mutableStateOf<String?>(null)
        private set

    fun setOwnerType(next: PrefabOwner, animations: () -> Map<String, AnimationAsset> = { emptyMap() }): Boolean =
        changePlacement { it.convertOwner(next, root, animations()) }

    fun setConditions(next: List<PrefabCondition>): Boolean {
        if (readOnly) return false
        if (prefab.ownerType == PrefabOwner.SCENE && next.any { it.search != ComponentSearch.SELF }) return false
        val before = prefab
        val after = before.withConditions(next)
        if (after.conditions == before.conditions || after.conditions.size != next.size) return false
        fun apply(value: ScenePrefab) {
            placementIssue = null
            prefab = value
            changes.mark(SOURCE)
        }
        apply(after)
        history.record(SnapshotStep(this, UndoLabel.EDIT, before, { prefab }, ::apply), null)
        return true
    }

    fun setBase(base: String?): Boolean = changePlacement { previous ->
        val next = previous.withBase(base)
        if (base != null) {
            val result = ScenePrefabs.evaluate(next, side = context.side)
            require(result.diagnostics.isEmpty()) { result.diagnostics.joinToString { it.message } }
            if (next.ownerType == PrefabOwner.SCENE) {
                Scene(SceneContext.data(context.side)).use { scene ->
                    PrefabPlacement.check(result, scene)?.let { error(it) }
                }
            } else {
                Scene(context).use { scene ->
                    val errors = PrefabOpApplier.mountForEditing(scene.create(root.name), next)
                    require(errors.isEmpty()) { errors.joinToString { it.message } }
                }
            }
        }
        next
    }

    private inline fun changePlacement(change: (ScenePrefab) -> ScenePrefab): Boolean {
        placementIssue = null
        val candidate = runCatching { change(prefab) }.getOrElse {
            placementIssue = it.message ?: it.javaClass.simpleName
            return false
        }
        return applyPrefabTransform { candidate }
    }

    fun resetPoseToBase(node: SceneObject): Boolean {
        val path = PrefabOpEditor.relativePath(root, node)
        return applyPrefabTransform { PrefabOpEditor.resetPose(it, path) }
    }

    fun resetEnabledToBase(node: SceneObject): Boolean {
        val path = PrefabOpEditor.relativePath(root, node)
        return applyPrefabTransform { PrefabOpEditor.resetEnabled(it, path) }
    }

    fun resetComponentToBase(node: ComponentOwner, id: UUID): Boolean {
        if (!belongsToRoot(node)) return false
        return applyPrefabTransform { PrefabOpEditor.resetComponent(it, ownerPath(node), id, node is Scene) }
    }

    fun ownsBrokenOp(issue: PrefabDiagnostic): Boolean =
        issue.prefabId == "<editor>" && issue.op != null &&
            prefab.ops.getOrNull(issue.opIndex) == issue.op && issue in diagnostics

    fun applyGenerated(components: List<GeneratedComponent>): Boolean {
        if (readOnly || components.isEmpty()) return false
        return applyPrefabTransform { initial ->
            var next = initial
            for (entry in components) {
                if (!belongsToRoot(entry.target)) continue
                val encoded = SceneComponentData.encode(entry.value, enabled = true, syncOnly = false) ?: continue
                val wrapped = SceneComponentData.Value(entry.value, true)
                SceneComponentData.validatePrefab(entry.target, entry.id, wrapped)
                next = PrefabOpEditor.setComponent(
                    next,
                    PrefabOpEditor.relativePath(root, entry.target),
                    entry.id,
                    encoded,
                )
            }
            next
        }
    }

    fun rebindBrokenOp(issue: PrefabDiagnostic, newPath: List<String>): Boolean =
        ownsBrokenOp(issue) && applyPrefabTransform { PrefabOpEditor.rebindOp(it, issue.opIndex, newPath) }

    fun removeBrokenOp(issue: PrefabDiagnostic): Boolean =
        ownsBrokenOp(issue) && applyPrefabTransform { PrefabOpEditor.removeOp(it, issue.opIndex) }

    private inline fun applyPrefabTransform(transform: (ScenePrefab) -> ScenePrefab): Boolean {
        if (readOnly) return false
        val previous = prefab
        val next = transform(previous)
        if (next == previous) return false
        rebuildFromPrefab(next)
        history.record(SnapshotStep(this, UndoLabel.EDIT, previous, { prefab }, ::rebuildFromPrefab), null)
        return true
    }

    private fun apply(edit: SceneEdit): Boolean {
        if (readOnly || !runCatching { edit.applyTo(root) }.getOrDefault(false)) return false
        changes.mark(*edit.channels())
        return true
    }

    internal fun rebuildFromPrefab(target: ScenePrefab) {
        placementIssue = null
        prefab = target
        root.setSceneSource(null)
        for (child in root.children.toList()) {
            if (!child.isRemoved) child.remove()
        }
        for (id in scene.components.keys.toList()) scene.detachInternal(id, recordDefaultRemoval = false)
        scene.removedDefaults = null
        for (id in root.components.keys.toList()) {
            root.detachInternal(id, recordDefaultRemoval = false)
        }
        root.removedDefaults = null
        root.localTransform.setIdentity()
        root.enabled = root.defaultEnabled
        diagnostics = PrefabOpApplier.mountForEditing(root, target)
        changes.mark()
    }

    private fun reloadFromBase() {
        if (reloadingBase || readOnly || root.isRemoved || root.scene.isClosed) return
        reloadingBase = true
        try {
            if (!prefab.base.isNullOrBlank()) {
                clearAuthoredOverrides(root, isRoot = true)
                diagnostics = PrefabOpApplier.mountForEditing(root, prefab)
            } else {
                for (child in root.children.toList()) reloadNestedSources(child)
                refreshDiagnostics()
            }
            changes.mark()
        } finally {
            reloadingBase = false
        }
    }

    private fun reloadNestedSources(node: SceneObject) {
        if (node.isRemoved) return
        if (node.sceneSource != null && !node.sourceManagedSources) node.reloadSceneSource()
        for (child in node.children.toList()) reloadNestedSources(child)
    }

    private fun clearAuthoredOverrides(node: SceneObject, isRoot: Boolean) {
        for (child in node.children.toList()) {
            if (!child.isImported) {
                if (!child.isRemoved) child.remove()
            } else {
                clearAuthoredOverrides(child, isRoot = false)
            }
        }
        if (isRoot) clearComponentOverrides(node.scene)
        clearComponentOverrides(node)
        node.localTransform.set(node.baseTransform())
        node.enabled = node.defaultEnabled
        if (!isRoot) node.resetSceneSourceOverride()
    }

    private fun clearComponentOverrides(node: ComponentOwner) {
        node.removedDefaults = null
        for (id in node.components.keys) {
            if (!node.hasDefaultComponent(id)) node.detachInternal(id, recordDefaultRemoval = false)
        }
        for ((id, definition) in node.defaultComponents.orEmpty()) {
            val value = definition.create() ?: continue
            val current = node.component(id)
            if (current == null || !sameComponentConfig(current, value.data) || node.componentEnabled(id) != value.enabled) {
                SceneComponentData.put(node, id, value)
            }
        }
    }

    internal fun refreshDiagnostics() {
        diagnosticsPending = false
        diagnostics = ScenePrefabs.evaluate(prefab, "<editor>", emptySet(), root.scene.context.side).diagnostics +
            ComponentHierarchy.diagnostics(root)
    }

    internal fun authoredPrefab(): ScenePrefab =
        prefab.withOps(SceneAddressRewriter.normalizeInternalAddresses(root, prefab.ops))

    override fun encode(): ByteArray = if (readOnly) original.copyOf() else authoredPrefab().bytes()

    override fun reload(bytes: ByteArray) {
        if (bytes.contentEquals(encode())) return
        scene.close()
        scene = Scene(context)
        root = scene.create("prefab")
        root.customSourceReloader = ::reloadFromBase
        original = bytes.copyOf()
        history.clear()
        load(bytes)
        changes.mark()
    }

    internal fun markSnapshotSaved() {
        saved = prefab
        isModified = false
        history.breakMerge()
        history.markSaved()
    }

    override fun markSaved() {
        markSnapshotSaved()
        ScenePrefabs.notifyCatalogChanged()
        Scene.reloadAll(LogicalSide.CLIENT)
    }

    override fun close() = scene.close()

    private fun load(bytes: ByteArray) {
        prefab = ScenePrefab.empty()
        diagnostics = emptyList()
        error = runCatching {
            if (bytes.isNotEmpty()) {
                val loaded = ScenePrefab.read(bytes.inputStream())
                prefab = loaded
                diagnostics = PrefabOpApplier.mountForEditing(root, loaded)
            }
        }.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
        markSnapshotSaved()
    }

    private inner class PrefabEditStep(
        private val sceneStep: SceneEditStep,
        private val before: ScenePrefab,
        private val after: ScenePrefab,
    ) : UndoStep {
        override val label: UndoLabel get() = sceneStep.label
        override val isEmpty: Boolean get() = sceneStep.isEmpty && before == after

        override fun undo(): Boolean {
            prefab = before
            val undone = sceneStep.undo()
            refreshDiagnostics()
            return undone
        }

        override fun redo(): Boolean {
            prefab = after
            val redone = sceneStep.redo()
            refreshDiagnostics()
            return redone
        }

        override fun merge(next: UndoStep): UndoStep? {
            if (next !is PrefabEditStep) return null
            val merged = sceneStep.merge(next.sceneStep) as? SceneEditStep ?: return null
            return PrefabEditStep(merged, before, next.after)
        }
    }
}

internal fun ScenePrefab.bytes(): ByteArray = ByteArrayOutputStream().use {
    write(it)
    it.toByteArray()
}
