package ru.hollowhorizon.hollowengine.client.ui.ide.files

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ru.hollowhorizon.hollowengine.client.history.*
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDocument
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import java.io.ByteArrayOutputStream
import java.util.*

internal class HollowIdePrefabDocument(
    bytes: ByteArray,
    private val context: SceneContext = ClientSceneContext(),
) : HollowIdeFileDocument, UndoOwner {
    private var scene = Scene(context)
    var root = scene.create("prefab")
        private set
    var prefab: ScenePrefab = ScenePrefab.empty()
        private set
    var diagnostics by mutableStateOf<List<PrefabDiagnostic>>(emptyList())
        private set
    var error: String? = null
        private set
    private var original = bytes.copyOf()
    private var reloadingBase = false

    override val history = UndoHistory()
    var revision by mutableIntStateOf(0)
        private set

    override val readOnly: Boolean get() = error != null
    override val isModified: Boolean get() = !history.isAtSaved

    init {
        root.customSourceReloader = ::reloadFromBase
        load(bytes)
    }

    fun edit(edit: SceneEdit, mergeKey: String? = null, recorded: Boolean = true): Boolean {
        if (readOnly || edit == edit.inverse()) return false
        root.resolveEditTarget(edit.target) ?: return false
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
        prefab = nextPrefab
        refreshDiagnostics()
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

    fun setBase(base: String?): Boolean = applyPrefabTransform { it.withBase(base) }

    fun resetPoseToBase(node: SceneObject): Boolean {
        val path = PrefabOpEditor.relativePath(root, node)
        return applyPrefabTransform { PrefabOpEditor.resetPose(it, path) }
    }

    fun resetEnabledToBase(node: SceneObject): Boolean {
        val path = PrefabOpEditor.relativePath(root, node)
        return applyPrefabTransform { PrefabOpEditor.resetEnabled(it, path) }
    }

    fun resetComponentToBase(node: SceneObject, id: UUID): Boolean {
        val path = PrefabOpEditor.relativePath(root, node)
        return applyPrefabTransform { PrefabOpEditor.resetComponent(it, path, id) }
    }

    fun ownsBrokenOp(issue: PrefabDiagnostic): Boolean =
        issue.prefabId == "<editor>" && issue.op != null &&
            prefab.ops.getOrNull(issue.opIndex) == issue.op && issue in diagnostics

    fun rebindBrokenOp(issue: PrefabDiagnostic, newPath: List<ScenePathSegment>): Boolean =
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
        revision++
        return true
    }

    internal fun rebuildFromPrefab(target: ScenePrefab) {
        prefab = target
        root.setSceneSource(null)
        for (child in root.children.toList()) {
            if (!child.isRemoved) child.remove()
        }
        for (id in root.components.keys.toList()) {
            root.detach(id)
        }
        root.removedDefaults = null
        root.localTransform.setIdentity()
        root.setEnabled(true)
        diagnostics = PrefabEvaluator.mountForEditing(root, target)
        revision++
    }

    private fun reloadFromBase() {
        if (reloadingBase || readOnly || root.isRemoved || root.scene.isClosed) return
        if (prefab.base.isNullOrBlank()) return
        reloadingBase = true
        try {
            clearAuthoredOverrides(root, isRoot = true)
            diagnostics = PrefabEvaluator.mountForEditing(root, prefab)
            revision++
        } finally {
            reloadingBase = false
        }
    }

    private fun clearAuthoredOverrides(node: SceneObject, isRoot: Boolean) {
        for (child in node.children.toList()) {
            if (child.createdId != null) {
                if (!child.isRemoved) child.remove()
            } else {
                clearAuthoredOverrides(child, isRoot = false)
            }
        }
        node.removedDefaults = null
        for ((id, current) in node.components.toMap()) {
            val baseline = node.defaultComponentEntry(id)
            if (baseline == null) {
                node.detachInternal(id, recordDefaultRemoval = false)
            } else if (current != baseline.value || node.componentEnabled(id) != baseline.enabled) {
                val restored = if (baseline.value is Updatable<*>) baseline.value.trySnapshot() else baseline.value
                if (current::class == restored::class) {
                    if (current != restored) node.setComponent(id, restored)
                    if (node.componentEnabled(id) != baseline.enabled) node.setComponentEnabled(id, baseline.enabled)
                } else {
                    node.detachInternal(id, recordDefaultRemoval = false)
                    node.attach(restored, id, baseline.enabled)
                }
            }
        }
        for ((id, baseline) in node.defaultComponents.orEmpty().toMap()) {
            if (node.component(id) == null) {
                val restored = if (baseline.value is Updatable<*>) baseline.value.trySnapshot() else baseline.value
                node.attach(restored, id, baseline.enabled)
            }
        }
        if (isRoot) {
            node.localTransform.setIdentity()
            node.setEnabled(true)
        } else {
            if (node.importedRestTransform != null) node.setImportedRestTransform(null)
            node.setEnabled(node.defaultEnabled)
        }
    }

    private fun refreshDiagnostics() {
        diagnostics = ScenePrefabs.evaluate(prefab, "<editor>", emptySet(), root.scene.context.side).diagnostics
    }

    override fun encode(): ByteArray = if (readOnly) original.copyOf()
    else prefab.withOps(PrefabOpEditor.normalizeInternalAddresses(root, prefab.ops)).bytes()

    override fun reload(bytes: ByteArray) {
        if (bytes.contentEquals(encode())) return
        scene.close()
        scene = Scene(context)
        root = scene.create("prefab")
        root.customSourceReloader = ::reloadFromBase
        original = bytes.copyOf()
        history.clear()
        load(bytes)
        revision++
    }

    override fun markSaved() {
        history.breakMerge()
        history.markSaved()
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
                diagnostics = PrefabEvaluator.mountForEditing(root, loaded)
            }
        }.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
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
