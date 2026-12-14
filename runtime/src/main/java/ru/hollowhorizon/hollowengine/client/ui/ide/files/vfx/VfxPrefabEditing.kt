package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.util.UUID

/** Creates a plain group [SceneObject] (no [VfxNodeSpec] component). */
internal fun HollowIdePrefabDocument.createVfxGroup(
    parent: SceneObject,
    preferredName: String = "Group",
): SceneObject {
    val taken = parent.children.mapTo(HashSet()) { it.name }
    val name = uniqueName(preferredName, taken)
    return addNode(parent, name, TrsTransformF(), enabled = true)
}

/** Creates an authored VFX subtree for [spec] (plus optional default children from [VfxBranch.defaultChildren]). */
internal fun HollowIdePrefabDocument.createVfxBranch(
    parent: SceneObject,
    spec: VfxNodeSpec,
    preferredName: String? = null,
    transform: VfxTransform = VfxBranch.defaultTransform(spec),
    defaultChildren: List<Pair<String, () -> VfxNodeSpec>> = VfxBranch.defaultChildren(spec),
): SceneObject {
    val taken = parent.children.mapTo(HashSet()) { it.name }
    val name = uniqueName((preferredName ?: VfxBranch.defaultNodeName(spec)).ifBlank { "Node" }, taken)
    val pose = TrsTransformF().setCompositionOf(
        transform.position,
        eulerRotationXyz(transform.rotation),
        transform.scale,
    )
    val created = addNode(parent, name, pose, enabled = true)
    check(setComponent(created, VfxBranch.settingsId, spec, enabled = true))
    VfxBranch.mesh(spec)?.let { mesh ->
        check(setComponent(created, VfxBranch.meshId, mesh, enabled = true))
    }
    for ((childName, childFactory) in defaultChildren) {
        createVfxBranch(created, childFactory(), preferredName = childName)
    }
    return created
}

/** Duplicate the complete branch so component order cannot affect attachment rules. */
internal fun HollowIdePrefabDocument.cloneVfxBranch(parent: SceneObject, source: SceneObject): SceneObject {
    val name = parent.uniqueChildName(source.name)
    val origin = source.address
    val destination = parent.address.child(name)
    val branch = ScenePrefab.branch(source)
    val copy = branch.withOps(branch.ops.map { op ->
        if (op !is PrefabOp.SetComponent) return@map op
        val node = source.resolveRelative(op.path) ?: return@map op
        val tag = op.component.copy()
        SceneAddressRewriter.remapSelfAddresses(tag, node.enclosingSourceRoot().address)
        SceneAddressRewriter.remapAddressPrefix(tag, origin.path, destination.path)
        val fixed = node.hasDefaultComponent(op.id) || op.id == VfxBranch.settingsId || op.id == VfxBranch.meshId
        op.copy(id = if (fixed) op.id else UUID.randomUUID(), component = tag)
    })
    check(edit(SceneEdit.Branch(parent.address, name, null, copy), recorded = false))
    return checkNotNull(parent.child(name))
}

internal fun HollowIdePrefabDocument.writeTypedComponent(
    owner: SceneObject,
    id: UUID,
    value: Any?,
    enabled: Boolean = true,
) {
    val current = owner.component(id)
    if (current == value && (value == null || owner.componentEnabled(id) == enabled)) return
    if (value == null) {
        removeComponent(owner, id)
        return
    }
    if (current != null && current::class != value::class) {
        removeComponent(owner, id)
    }
    setComponent(owner, id, value, enabled)
}

internal fun HollowIdePrefabDocument.applyNodePose(target: SceneObject, transform: VfxTransform) {
    setPose(
        target,
        TrsTransformF().setCompositionOf(transform.position, eulerRotationXyz(transform.rotation), transform.scale),
    )
}

internal fun HollowIdePrefabDocument.applyNodeSpec(
    target: SceneObject,
    beforeSpec: VfxNodeSpec?,
    spec: VfxNodeSpec,
) {
    val existing = VfxBranch.settingsBinding(target)
    val settingsId = existing ?: VfxBranch.settingsId
    val enabled = existing?.let(target::componentEnabled) ?: true
    if (target.component(settingsId) != spec) {
        writeTypedComponent(target, settingsId, spec, enabled)
    }
    val nextMesh = VfxBranch.mesh(spec)
    if (VfxBranch.mesh(beforeSpec)?.source != nextMesh?.source) {
        val binding = VfxBranch.meshBinding(target)
        if (binding != null) {
            val previous = target.component(binding) as Mesh
            writeTypedComponent(
                target,
                binding,
                nextMesh?.also { it.material = previous.material },
                target.componentEnabled(binding),
            )
        } else if (nextMesh != null) {
            writeTypedComponent(target, VfxBranch.meshId, nextMesh, enabled = true)
        }
    }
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
