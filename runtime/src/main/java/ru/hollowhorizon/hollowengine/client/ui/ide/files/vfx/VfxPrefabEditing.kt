package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.util.UUID

/** Builds an encoded scene branch directly from [spec], without wrapping in a legacy [VfxEffect]. */
internal fun encodeVfxBranch(
    spec: VfxNodeSpec,
    takenNames: MutableSet<String>,
    usedIds: MutableSet<UUID> = HashSet(),
): Pair<UUID, CompoundTag> {
    val id = UUID.randomUUID().also(usedIds::add)
    val preferred = spec.name.ifBlank { spec.id.ifBlank { "node" } }
    val name = uniqueName(preferred, takenNames).also(takenNames::add)
    val pose = TrsTransformF().setCompositionOf(
        spec.transform.position,
        eulerRotationXyz(spec.transform.rotation),
        spec.transform.scale,
    )
    val local = spec.withCommon(
        id = spec.id.ifBlank { id.toString() },
        name = "",
        enabled = true,
        transform = VfxTransform(rotation = spec.transform.rotation),
        children = emptyList(),
    )
    val components = CompoundTag()
    SceneComponentData.encode(local, enabled = true, syncOnly = false)?.let {
        components.put(VfxBranch.settingsId.toString(), it)
    }
    VfxBranch.mesh(spec)?.let { mesh ->
        SceneComponentData.encode(mesh, enabled = true, syncOnly = false)?.let {
            components.put(VfxBranch.meshId.toString(), it)
        }
    }
    val tag = CompoundTag().apply {
        putUUID("id", id)
        putString("name", name)
        putBoolean("enabled", spec.enabled)
        put("pose", SceneTreeData.writePose(pose))
        put("components", components)
        if (spec.children.isNotEmpty()) {
            val childNames = HashSet<String>()
            put("children", ListTag().apply {
                for (child in spec.children) add(encodeVfxBranch(child, childNames, usedIds).second)
            })
        }
    }
    return id to tag
}

/** Clones an existing [SceneObject] VFX subtree with fresh node/component UUIDs so duplicated curves keep their bindings. */
internal fun cloneVfxBranch(
    source: SceneObject,
    takenNames: MutableSet<String>,
): Pair<UUID, CompoundTag> {
    val id = UUID.randomUUID()
    val name = uniqueName(source.name, takenNames).also(takenNames::add)
    val pose = TrsTransformF().set(source.localTransform)
    val components = CompoundTag()
    val oldSettingsId = VfxBranch.settingsBinding(source)
    val newSettingsId = oldSettingsId?.let { UUID.randomUUID() }
    val oldSpec = VfxBranch.settings(source)
    for ((compId, value) in source.components) {
        val enabled = source.componentEnabled(compId)
        val (targetId, nextValue) = when {
            compId == oldSettingsId && newSettingsId != null && oldSpec != null ->
                newSettingsId to oldSpec.withCommon(id = newSettingsId.toString())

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
        SceneComponentData.encode(nextValue, enabled, syncOnly = false)?.let {
            components.put(targetId.toString(), it)
        }
    }
    val childNames = HashSet<String>()
    val children = ListTag().apply {
        for (child in VfxBranch.children(source)) {
            add(cloneVfxBranch(child, childNames).second)
        }
    }
    val tag = CompoundTag().apply {
        putUUID("id", id)
        putString("name", name)
        putBoolean("enabled", source.enabled)
        put("pose", SceneTreeData.writePose(pose))
        put("components", components)
        if (children.isNotEmpty()) put("children", children)
    }
    return id to tag
}

/** Writes specialized property edits to the same node and component operations as the prefab inspector. */
internal fun HollowIdePrefabDocument.editEffect(before: VfxEffect, after: VfxEffect) {
    val nodes = LinkedHashMap<String, SceneObject>()
    fun index(owner: SceneObject) {
        for (child in VfxBranch.children(owner)) {
            check(nodes.put(VfxBranch.alias(child), child) == null) { "Ambiguous effect node alias" }
            index(child)
        }
    }
    index(root)
    val previousNodes = before.walk().associateBy { it.id }
    val nextNodes = after.walk().associateBy { it.id }
    val orders = ArrayList<List<List<ScenePathSegment>>>()
    fun apply(edit: SceneEdit) {
        if (edit == edit.inverse()) return
        check(edit(edit, recorded = false)) { "Cannot edit effect target ${edit.target}" }
    }
    fun component(owner: SceneObject, id: UUID, value: Any?, enabled: Boolean = true) {
        if (owner.component(id) == value && (value == null || owner.componentEnabled(id) == enabled)) return
        var previous = owner.editComponentData(id, false)
        val next = value?.let { checkNotNull(SceneComponentData.encode(it, enabled)) }
        if (value != null && owner.component(id)?.let { it::class != value::class } == true) {
            apply(SceneEdit.Component(owner.address, id, previous, null))
            previous = null
        }
        apply(SceneEdit.Component(owner.address, id, previous, next))
    }
    fun visit(specs: List<VfxNodeSpec>, owner: SceneObject) {
        for (spec in specs) {
            var target = nodes[spec.id]
            if (target == null) {
                VfxBranch.inspect(VfxBranch.import(VfxEffect(nodes = listOf(spec.withCommon(children = emptyList()))))) { imported ->
                    val child = VfxBranch.children(imported).single()
                    val id = checkNotNull(child.createdId)
                    val branch = child.editBranchData(false)
                    val taken = owner.children.mapTo(HashSet()) { it.name }
                    branch.putString("name", uniqueName(child.name, taken))
                    apply(SceneEdit.Branch(owner.address, id, null, branch))
                    target = checkNotNull(root.scene.resolve(SceneAddress(id)))
                }
                nodes[spec.id] = checkNotNull(target)
            }
            val node = checkNotNull(target)
            val old = previousNodes[spec.id]
            if (node.parent !== owner) {
                val oldParent = checkNotNull(node.parent)
                if (owner.children.any { it !== node && it.name == node.name }) {
                    val taken = HashSet<String>()
                    owner.children.mapTo(taken) { it.name }
                    oldParent.children.filter { it !== node }.mapTo(taken) { it.name }
                    apply(SceneEdit.Rename(node.address, node.name, uniqueName(node.name, taken)))
                }
                apply(SceneEdit.Move(node.address, oldParent.address, owner.address))
            }
            if (old != null && old.name != spec.name && node.name != spec.name && spec.name.isNotBlank()) {
                if (owner.children.none { it !== node && it.name == spec.name }) {
                    apply(SceneEdit.Rename(node.address, node.name, spec.name))
                }
            }
            if (node.enabled != spec.enabled) apply(SceneEdit.Enable(node.address, node.enabled, spec.enabled))
            if (old?.transform != spec.transform) {
                val pose = TrsTransformF().setCompositionOf(
                    spec.transform.position, eulerRotationXyz(spec.transform.rotation), spec.transform.scale,
                )
                apply(SceneEdit.Pose(node.address, node.editPoseData(), SceneTreeData.writePose(pose)))
            }
            val settings = node.components.entries.firstOrNull { it.value is VfxNodeSpec }
            val local = spec.withCommon(
                name = "", enabled = true, transform = VfxTransform(rotation = spec.transform.rotation),
                children = emptyList(),
            )
            if (settings != null && settings.value != local) {
                component(node, settings.key, local, node.componentEnabled(settings.key))
            }
            val mesh = VfxBranch.mesh(spec)
            if (old != null && mesh != VfxBranch.mesh(old)) {
                val binding = VfxBranch.meshBinding(node)
                if (binding != null) {
                    val previous = node.component(binding) as Mesh
                    component(node, binding, mesh?.copy(material = previous.material), node.componentEnabled(binding))
                }
            }
            visit(spec.children, node)
        }
        val ordered = specs.mapNotNull { nodes[it.id]?.takeIf { node -> node.createdId != null } }
        if (owner.children.filter { it in ordered } != ordered) {
            orders += ordered.map { PrefabOpEditor.relativePath(root, it) }
        }
    }
    visit(after.nodes, root)
    for (spec in previousNodes.values.reversed()) {
        if (spec.id in nextNodes) continue
        val node = nodes[spec.id] ?: continue
        if (node.isRemoved) continue
        val id = checkNotNull(node.createdId) { "Inherited nodes must be edited in their source prefab" }
        apply(SceneEdit.Branch(checkNotNull(node.parent).address, id, node.editBranchData(false), null))
    }

    val tracks = after.timeline.tracks.groupBy(VfxTrack::node)
    for (spec in nextNodes.values) {
        val node = checkNotNull(nodes[spec.id])
        val settings = node.components.entries.firstOrNull { it.value is VfxNodeSpec }?.key
        val entry = node.components.entries.firstOrNull { it.value is VfxCurves }
        val retained = (entry?.value as? VfxCurves)?.tracks.orEmpty()
            .filter { it.binding != null && it.binding != settings }
        val curves = retained + tracks[spec.id].orEmpty().map {
            val placement = when (it.property) {
                VfxProperty.POSITION, VfxProperty.ROTATION, VfxProperty.SCALE, VfxProperty.ENABLED -> true
                else -> false
            }
            VfxNodeCurve(it.property, it.curves, if (placement) null else settings)
        }
        if (curves.isNotEmpty()) {
            component(node, entry?.key ?: UUID.randomUUID(), VfxCurves(curves), entry?.let { node.componentEnabled(it.key) } ?: true)
        } else if (entry != null) {
            component(node, entry.key, null)
        }
    }
    val clock = root.components.entries.firstOrNull { it.value is VfxComponent && (it.value as VfxComponent).timeline != null }
    if (clock != null) {
        val value = clock.value as VfxComponent
        component(root, clock.key, value.copy(timeline = after.timeline.copy(
            tracks = after.timeline.tracks.filter { it.node !in nextNodes },
        )), root.componentEnabled(clock.key))
    }
    val reordered = orders.fold(prefab, ::reorderBranches)
    if (reordered.ops != prefab.ops) rebuildFromPrefab(reordered)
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

