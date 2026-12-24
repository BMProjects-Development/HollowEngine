package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.SceneBranchCopy
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import ru.hollowhorizon.hollowengine.common.vfx.*

/** Creates a plain group [SceneObject] (no [VfxNodeSpec] component). */
internal fun HollowIdePrefabDocument.createVfxGroup(
    parent: SceneObject,
    preferredName: String = "Group",
): SceneObject {
    val taken = parent.children.mapTo(HashSet()) { it.name }
    val name = uniqueName(preferredName, taken)
    return addNode(parent, name, TrsTransformF(), enabled = true)
}

/** Duplicate the complete branch so component order cannot affect attachment rules. */
internal fun HollowIdePrefabDocument.cloneVfxBranch(parent: SceneObject, source: SceneObject): SceneObject {
    val insertion = SceneBranchCopy(requireNotNull(root.resolveEditTarget(source.address))).insertion(parent)
    check(edit(insertion, recorded = false))
    return checkNotNull(parent.child(insertion.name))
}

internal fun HollowIdePrefabDocument.applyNodePose(target: SceneObject, transform: VfxTransform) {
    setPose(
        target,
        TrsTransformF().setCompositionOf(transform.position, eulerRotationXyz(transform.rotation), transform.scale),
    )
}

internal fun HollowIdePrefabDocument.applyNodeSpec(target: SceneObject, spec: ComponentConfig) {
    val id = VfxBranch.settingsBinding(target) ?: return
    val before = target.component(id) as? ComponentConfig ?: return
    if (before.sameFields(spec)) return
    check(setComponent(target, id, spec, target.componentEnabled(id)))
    val source = VfxBranch.meshSource(spec) ?: return
    if (VfxBranch.meshSource(before) == source) return
    val meshId = VfxBranch.meshBinding(target)
    val mesh = meshId?.let(target::component) as? ComponentConfig ?: ComponentConfig.of<Mesh>()
    check(setComponent(target, meshId ?: VfxBranch.meshId, mesh.with(Mesh::source, source),
        meshId?.let(target::componentEnabled) ?: true))
}

/** Move each authored branch together with its dependent operations. */
internal fun reorderBranches(prefab: ScenePrefab, paths: List<List<String>>): ScenePrefab {
    fun branch(op: PrefabOp): List<String>? {
        val path = when (op) {
            is PrefabOp.AddNode -> op.parent + op.name
            is PrefabOp.SetPose -> op.path
            is PrefabOp.SetEnabled -> op.path
            is PrefabOp.SetComponent -> op.path
            is PrefabOp.RemoveComponent -> op.path
            is PrefabOp.SetSource -> op.path
        }
        return paths.firstOrNull { path.take(it.size) == it }
    }
    val groups = prefab.ops.groupBy(::branch)
    val reordered = paths.flatMap { groups[it].orEmpty() }
    var inserted = false
    val ops = buildList {
        for (op in prefab.ops) {
            if (branch(op) == null) add(op)
            else if (!inserted) {
                addAll(reordered)
                inserted = true
            }
        }
    }
    return prefab.withOps(ops)
}

internal fun uniqueName(preferred: String, taken: Set<String>): String {
    if (preferred !in taken) return preferred
    var suffix = 2
    while ("$preferred ($suffix)" in taken) suffix++
    return "$preferred ($suffix)"
}
