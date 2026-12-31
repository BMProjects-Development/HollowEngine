package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.UiContainer
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSceneView
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSurface
import ru.hollowhorizon.hollowengine.common.ui.scene.UiWidget
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import java.util.UUID

/** Freeze local addresses before a cut or a document close invalidates their source nodes. */
internal class SceneBranchCopy(source: SceneObject) {
    private val name = source.name
    private val origin = source.address
    private val fixed = mutableSetOf<Pair<List<String>, UUID>>()
    private val branch = ScenePrefab.branch(source).let { prefab ->
        prefab.withOps(prefab.ops.map { op ->
            if (op !is PrefabOp.SetComponent) return@map op
            val node = source.resolveRelative(op.path) ?: return@map op
            val tag = op.component.copy()
            SceneAddressRewriter.remapSelfAddresses(tag, node.enclosingSourceRoot().address)
            if (node.hasDefaultComponent(op.id) || op.id == VfxBranch.settingsId || op.id == VfxBranch.meshId)
                fixed += op.path to op.id
            op.copy(component = tag)
        })
    }

    fun insertion(parent: SceneObject): SceneEdit.Branch {
        val next = parent.uniqueChildName(name)
        val destination = parent.address.child(next)
        val copy = branch.withOps(branch.ops.map { op ->
            if (op !is PrefabOp.SetComponent) return@map op
            val tag = op.component.copy()
            SceneAddressRewriter.remapAddressPrefix(tag, origin.path, destination.path)
            val id = if (op.path to op.id in fixed) op.id else UUID.randomUUID()
            op.copy(id = id, component = tag)
        })
        return SceneEdit.Branch(parent.address, next, null, copy)
    }
}

/** Shared by scene tabs. Only the serialized branch survives its originating document. */
private var clipboard: SceneBranchCopy? = null

internal fun SceneEditorState.branchShortcut(key: Int, modifiers: Int, repeat: Boolean): Boolean {
    if (ui.mode == SurfaceMode.RESULT || ui.textEdit != null || ui.gesture != null || gizmo.isBusy || ui.targeting)
        return false
    val copy = HollowKeys.COPY.matches(key, modifiers)
    val paste = HollowKeys.PASTE.matches(key, modifiers)
    val cut = HollowKeys.CUT.matches(key, modifiers)
    val duplicate = HollowKeys.DUPLICATE.matches(key, modifiers)
    if (!copy && !paste && !cut && !duplicate) return false
    if (repeat) return true
    if (!copy && prefabDocument.readOnly) return false
    val selected = selectedAddress?.let(vfxDocument::node)
    if (paste) {
        val snapshot = clipboard ?: return false
        val parent = when {
            selected == null -> if (ui.mode == SurfaceMode.UI) ui.address?.let(vfxDocument::node) ?: root else root
            selected.hasType<UiSceneView>(true) -> selected
            selected.hasType<UiContainer>(true) || selected.hasType<UiSurface>(true) -> selected
            selected.hasType<UiWidget>(true) -> selected.parent ?: return false
            else -> selected
        }
        if (parent.isSynthetic || ComponentHierarchy.childProblem(parent) != null) return false
        return insertBranch(this, parent, snapshot.insertion(parent))
    }
    val node = selected ?: return false
    if (node === root || node.isImported || node.isSynthetic) return false
    if (duplicate) {
        val parent = node.parent?.takeUnless { it === root }?.address
        val created = vfxDocument.duplicateNode(node.address) ?: return false
        revealNode(parent)
        selectNode(created)
        return true
    }
    val snapshot = SceneBranchCopy(prefabDocument.root.resolveEditTarget(node.address) ?: return false)
    if (cut && !removeNode(this, node)) return false
    clipboard = snapshot
    return true
}
