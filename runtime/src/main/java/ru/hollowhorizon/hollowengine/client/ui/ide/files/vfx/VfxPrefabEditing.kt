package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.util.UUID

/** Creates an authored VFX subtree directly from [spec] without intermediate NBT serialization. */
internal fun HollowIdePrefabDocument.createVfxBranch(
    parent: SceneObject,
    spec: VfxNodeSpec,
    recursive: Boolean = true,
): SceneObject {
    val taken = parent.children.mapTo(HashSet()) { it.name }
    val preferred = spec.name.ifBlank { spec.id.ifBlank { "node" } }
    val name = uniqueName(preferred, taken)
    val pose = TrsTransformF().setCompositionOf(
        spec.transform.position,
        eulerRotationXyz(spec.transform.rotation),
        spec.transform.scale,
    )
    val id = UUID.randomUUID()
    val created = addNode(parent, name, pose, spec.enabled, id)
    val local = spec.withCommon(
        id = spec.id.ifBlank { id.toString() },
        name = "",
        enabled = true,
        transform = VfxTransform(rotation = spec.transform.rotation),
        children = emptyList(),
    )
    setComponent(created, VfxBranch.settingsId, local, enabled = true)
    VfxBranch.mesh(spec)?.let { mesh ->
        setComponent(created, VfxBranch.meshId, mesh, enabled = true)
    }
    if (recursive) {
        for (child in spec.children) createVfxBranch(created, child, recursive = true)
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
    val settingsId = VfxBranch.settingsBinding(target)
    val stored = settingsId?.let { target.component(it) as? VfxNodeSpec }
    if (stored != null && stored.transform.rotation != transform.rotation) {
        writeTypedComponent(
            target,
            settingsId,
            stored.withCommon(transform = VfxTransform(rotation = transform.rotation)),
            target.componentEnabled(settingsId),
        )
    }
}

internal fun HollowIdePrefabDocument.applyNodeSettings(
    target: SceneObject,
    beforeSpec: VfxNodeSpec,
    spec: VfxNodeSpec,
) {
    val owner = target.parent ?: root
    if (target.createdId != null && spec.name.isNotBlank() && spec.name != target.name &&
        owner.children.none { it !== target && it.name == spec.name }
    ) {
        renameNode(target, spec.name)
    }
    if (target.enabled != spec.enabled) {
        setEnabled(target, spec.enabled)
    }
    if (beforeSpec.transform != spec.transform) {
        setPose(
            target,
            TrsTransformF().setCompositionOf(
                spec.transform.position,
                eulerRotationXyz(spec.transform.rotation),
                spec.transform.scale,
            ),
        )
    }
    val settingsId = VfxBranch.settingsBinding(target)
    if (settingsId != null) {
        val local = spec.withCommon(
            name = "",
            enabled = true,
            transform = VfxTransform(rotation = spec.transform.rotation),
            children = emptyList(),
        )
        if (target.component(settingsId) != local) {
            writeTypedComponent(target, settingsId, local, target.componentEnabled(settingsId))
        }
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
        }
    }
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
    batch {
        fun visit(specs: List<VfxNodeSpec>, owner: SceneObject) {
            for (spec in specs) {
                val target = nodes[spec.id] ?: createVfxBranch(owner, spec, recursive = false).also {
                    nodes[spec.id] = it
                }
                val old = previousNodes[spec.id]
                if (target.parent !== owner) {
                    val oldParent = checkNotNull(target.parent)
                    if (owner.children.any { it !== target && it.name == target.name }) {
                        val taken = HashSet<String>()
                        owner.children.mapTo(taken) { it.name }
                        oldParent.children.filter { it !== target }.mapTo(taken) { it.name }
                        check(renameNode(target, uniqueName(target.name, taken))) { "Cannot rename moved effect target" }
                    }
                    check(moveNode(target, owner)) { "Cannot move effect target ${target.address}" }
                }
                if (old != null && old.name != spec.name && target.name != spec.name && spec.name.isNotBlank()) {
                    if (owner.children.none { it !== target && it.name == spec.name }) {
                        check(renameNode(target, spec.name)) { "Cannot rename effect target ${target.address}" }
                    }
                }
                if (target.enabled != spec.enabled) setEnabled(target, spec.enabled)
                if (old?.transform != spec.transform) {
                    setPose(
                        target,
                        TrsTransformF().setCompositionOf(
                            spec.transform.position,
                            eulerRotationXyz(spec.transform.rotation),
                            spec.transform.scale,
                        ),
                    )
                }
                val settings = target.components.entries.firstOrNull { it.value is VfxNodeSpec }
                val local = spec.withCommon(
                    name = "",
                    enabled = true,
                    transform = VfxTransform(rotation = spec.transform.rotation),
                    children = emptyList(),
                )
                if (settings != null && settings.value != local) {
                    writeTypedComponent(target, settings.key, local, target.componentEnabled(settings.key))
                }
                val mesh = VfxBranch.mesh(spec)
                if (old != null && mesh != VfxBranch.mesh(old)) {
                    val binding = VfxBranch.meshBinding(target)
                    if (binding != null) {
                        val previous = target.component(binding) as Mesh
                        writeTypedComponent(target, binding, mesh?.copy(material = previous.material), target.componentEnabled(binding))
                    }
                }
                visit(spec.children, target)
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
            check(node.createdId != null) { "Inherited nodes must be edited in their source prefab" }
            removeNode(node)
        }

        val tracks = after.timeline.tracks.groupBy(VfxTrack::node)
        for (spec in nextNodes.values) {
            val node = checkNotNull(nodes[spec.id])
            val settings = VfxBranch.settingsBinding(node)
            val curves = tracks[spec.id].orEmpty().map {
                val placement = when (it.property) {
                    VfxProperty.POSITION, VfxProperty.ROTATION, VfxProperty.SCALE, VfxProperty.ENABLED -> true
                    else -> false
                }
                VfxNodeCurve(it.property, it.curves, if (placement) null else settings)
            }
            writeNodeCurves(node, settings, curves)
        }
        VfxBranch.clockBinding(root)?.let { (clockId, clock) ->
            writeTypedComponent(
                root,
                clockId,
                clock.copy(timeline = after.timeline.copy(tracks = after.timeline.tracks.filter { it.node !in nextNodes })),
                root.componentEnabled(clockId),
            )
        }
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

