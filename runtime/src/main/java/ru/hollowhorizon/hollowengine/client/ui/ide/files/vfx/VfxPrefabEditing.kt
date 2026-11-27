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
    return addNode(parent, name, TrsTransformF(), enabled = true, id = UUID.randomUUID())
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
    val id = UUID.randomUUID()
    val created = addNode(parent, name, pose, enabled = true, id = id)
    setComponent(created, VfxBranch.settingsId, spec, enabled = true)
    VfxBranch.mesh(spec)?.let { mesh ->
        setComponent(created, VfxBranch.meshId, mesh, enabled = true)
    }
    for ((childName, childFactory) in defaultChildren) {
        createVfxBranch(created, childFactory(), preferredName = childName)
    }
    return created
}

/** Clones an existing [SceneObject] VFX subtree directly with fresh node/component UUIDs. */
internal fun HollowIdePrefabDocument.cloneVfxBranch(parent: SceneObject, source: SceneObject): SceneObject {
    val taken = parent.children.mapTo(HashSet()) { it.name }
    val name = uniqueName(source.name, taken)
    val pose = TrsTransformF().set(source.localTransform)
    val created = addNode(parent, name, pose, source.enabled)
    val oldSettingsId = VfxBranch.settingsBinding(source)
    val newSettingsId = oldSettingsId?.let { UUID.randomUUID() }
    for ((compId, value) in source.components) {
        val enabled = source.componentEnabled(compId)
        val (targetId, nextValue) = when {
            compId == oldSettingsId && newSettingsId != null -> newSettingsId to value
            value is VfxCurves -> {
                val remapped = value.tracks.map { track ->
                    if (track.binding == oldSettingsId && newSettingsId != null) {
                        track.copy(binding = newSettingsId)
                    } else track
                }
                UUID.randomUUID() to VfxCurves(remapped)
            }

            else -> UUID.randomUUID() to value
        }
        setComponent(created, targetId, nextValue, enabled)
    }
    for (child in VfxBranch.children(source)) {
        cloneVfxBranch(created, child)
    }
    return created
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

internal fun HollowIdePrefabDocument.writeNodeCurves(
    owner: SceneObject,
    settingsBinding: UUID?,
    nextCurves: List<VfxNodeCurve>,
) {
    val entry = owner.components.entries.firstOrNull { it.value is VfxCurves }
    val retained = (entry?.value as? VfxCurves)?.tracks.orEmpty()
        .filter { it.binding != null && it.binding != settingsBinding }
    val combined = retained + nextCurves
    if (combined.isNotEmpty()) {
        val enabled = entry?.let { owner.componentEnabled(it.key) } ?: true
        writeTypedComponent(owner, entry?.key ?: UUID.randomUUID(), VfxCurves(combined), enabled)
    } else if (entry != null) {
        writeTypedComponent(owner, entry.key, null)
    }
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
    val settingsId = VfxBranch.settingsBinding(target) ?: VfxBranch.settingsId
    val enabled = if (VfxBranch.settingsBinding(target) != null) target.componentEnabled(settingsId) else true
    if (target.component(settingsId) != spec) {
        writeTypedComponent(target, settingsId, spec, enabled)
    }
    val nextMesh = VfxBranch.mesh(spec)
    if (VfxBranch.mesh(beforeSpec) != nextMesh) {
        val binding = VfxBranch.meshBinding(target)
        if (binding != null) {
            val previous = target.component(binding) as Mesh
            writeTypedComponent(
                target,
                binding,
                nextMesh?.copy(material = previous.material),
                target.componentEnabled(binding),
            )
        } else if (nextMesh != null) {
            writeTypedComponent(target, VfxBranch.meshId, nextMesh, enabled = true)
        }
    }
}

/** Move each authored branch together with its dependent operations. */
internal fun reorderBranches(prefab: ScenePrefab, paths: List<List<ScenePathSegment>>): ScenePrefab {
    fun branch(op: PrefabOp): List<ScenePathSegment>? {
        val path = when (op) {
            is PrefabOp.AddNode -> op.parent + ScenePathSegment(op.name)
            is PrefabOp.MountPrefab -> op.parent + ScenePathSegment(op.name)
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
