@file:UseSerializers(ForUuid::class, ForCompoundNBT::class)

package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.models.ModelArmature
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForCompoundNBT
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import java.util.UUID

/** Explicit layered operation recorded in a [ScenePrefab] without runtime or save-time NBT diffing. */
@Serializable
sealed interface PrefabOp {
    @Serializable
    @SerialName("add_node")
    data class AddNode(
        val parent: List<ScenePathSegment> = emptyList(),
        val name: String,
        val pose: CompoundTag? = null,
        val enabled: Boolean = true,
        val id: UUID = UUID.randomUUID(),
    ) : PrefabOp

    @Serializable
    @SerialName("mount_prefab")
    data class MountPrefab(
        val parent: List<ScenePathSegment> = emptyList(),
        val name: String,
        val prefab: String,
        val pose: CompoundTag? = null,
        val enabled: Boolean = true,
        val id: UUID = UUID.randomUUID(),
    ) : PrefabOp

    @Serializable
    @SerialName("set_pose")
    data class SetPose(
        val path: List<ScenePathSegment>,
        val pose: CompoundTag,
    ) : PrefabOp

    @Serializable
    @SerialName("set_enabled")
    data class SetEnabled(
        val path: List<ScenePathSegment>,
        val enabled: Boolean,
    ) : PrefabOp

    @Serializable
    @SerialName("set_component")
    data class SetComponent(
        val path: List<ScenePathSegment> = emptyList(),
        val id: UUID,
        val component: CompoundTag,
    ) : PrefabOp

    @Serializable
    @SerialName("remove_component")
    data class RemoveComponent(
        val path: List<ScenePathSegment> = emptyList(),
        val id: UUID,
    ) : PrefabOp

    @Serializable
    @SerialName("set_source")
    data class SetSource(
        val path: List<ScenePathSegment>,
        val source: String? = null,
    ) : PrefabOp
}

enum class PrefabDiagnosticKind {
    MISSING_BASE,
    CYCLIC_BASE,
    MISSING_TARGET_NODE,
    MISSING_COMPONENT,
    INVALID_DATA,
}

data class PrefabDiagnostic(
    val prefabId: String,
    val opIndex: Int,
    val op: PrefabOp?,
    val kind: PrefabDiagnosticKind,
    val message: String,
)

internal class EvaluatedNode(
    var pose: CompoundTag? = null,
    var enabled: Boolean? = null,
    var source: String? = null,
    var authoredId: UUID? = null,
    val components: LinkedHashMap<UUID, CompoundTag> = LinkedHashMap(),
    val removedComponents: LinkedHashSet<UUID> = LinkedHashSet(),
    val children: LinkedHashMap<ScenePathSegment, EvaluatedNode> = LinkedHashMap(),
    val mountedOps: MutableList<PrefabOp> = ArrayList(),
)

internal data class EvaluatedPrefab(
    val root: EvaluatedNode,
    val diagnostics: List<PrefabDiagnostic>,
    val dependencies: Set<ResourceLocation>,
    val pending: Boolean,
)

internal object PrefabEvaluator {
    private data class Layer(val id: String, val prefab: ScenePrefab)

    fun evaluate(
        prefab: ScenePrefab,
        selfId: String = "<inline>",
        ancestorIds: Set<ResourceLocation> = emptySet(),
        side: ru.hollowhorizon.hollowengine.common.events.LogicalSide =
            ru.hollowhorizon.hollowengine.common.events.LogicalSide.SERVER,
    ): EvaluatedPrefab {
        val diagnostics = ArrayList<PrefabDiagnostic>()
        val dependencies = LinkedHashSet<ResourceLocation>()
        val visiting = LinkedHashSet<ResourceLocation>()
        ScenePrefabs.parse(selfId)?.let { id ->
            if (id in ancestorIds) {
                diagnostics += PrefabDiagnostic(
                    selfId,
                    -1,
                    null,
                    PrefabDiagnosticKind.CYCLIC_BASE,
                    "Cyclic prefab inheritance involving '$selfId'",
                )
                return EvaluatedPrefab(EvaluatedNode(), diagnostics, dependencies, pending = false)
            }
            visiting += id
            dependencies += id
        }

        val layers = ArrayList<Layer>()
        layers += Layer(selfId, prefab)
        var pending = prefab.pending
        var currentBase = prefab.base
        while (!currentBase.isNullOrBlank()) {
            val baseId = ScenePrefabs.parse(currentBase)
            if (baseId == null) {
                diagnostics += PrefabDiagnostic(
                    selfId,
                    -1,
                    null,
                    PrefabDiagnosticKind.MISSING_BASE,
                    "Invalid base prefab '$currentBase'",
                )
                break
            }
            if (baseId in ancestorIds || !visiting.add(baseId)) {
                diagnostics += PrefabDiagnostic(
                    selfId,
                    -1,
                    null,
                    PrefabDiagnosticKind.CYCLIC_BASE,
                    "Cyclic base prefab '$baseId'",
                )
                break
            }
            dependencies += baseId
            val basePrefab = ScenePrefabs.get(baseId, side)
            if (basePrefab == null) {
                diagnostics += PrefabDiagnostic(
                    selfId,
                    -1,
                    null,
                    PrefabDiagnosticKind.MISSING_BASE,
                    "Missing base prefab '$baseId'",
                )
                break
            }
            if (basePrefab.pending) pending = true
            layers += Layer(baseId.toString(), basePrefab)
            currentBase = basePrefab.base
        }

        val root = EvaluatedNode()
        val mountedScratch = HashMap<EvaluatedNode, EvaluatedPrefab>()
        for (layer in layers.asReversed()) {
            val layerPending = layer.prefab.pending
            for ((index, op) in layer.prefab.ops.withIndex()) {
                applyLayerOp(
                    root,
                    op,
                    layer.id,
                    index,
                    allowDeferOnPending = pending && !layerPending,
                    ancestorIds = ancestorIds + dependencies,
                    side = side,
                    mountedScratch = mountedScratch,
                    diagnostics = diagnostics,
                )
            }
        }
        return EvaluatedPrefab(root, diagnostics, dependencies, pending)
    }

    private fun applyLayerOp(
        root: EvaluatedNode,
        op: PrefabOp,
        layerId: String,
        opIndex: Int,
        allowDeferOnPending: Boolean,
        ancestorIds: Set<ResourceLocation>,
        side: ru.hollowhorizon.hollowengine.common.events.LogicalSide,
        mountedScratch: MutableMap<EvaluatedNode, EvaluatedPrefab>,
        diagnostics: MutableList<PrefabDiagnostic>,
    ) {
        val targetPath = when (op) {
            is PrefabOp.AddNode -> op.parent
            is PrefabOp.MountPrefab -> op.parent
            is PrefabOp.SetPose -> op.path
            is PrefabOp.SetEnabled -> op.path
            is PrefabOp.SetComponent -> op.path
            is PrefabOp.RemoveComponent -> op.path
            is PrefabOp.SetSource -> op.path
        }

        val walk = resolveInEvaluated(root, targetPath)
        when (walk) {
            is WalkResult.Found -> {
                val target = walk.node
                when (op) {
                    is PrefabOp.AddNode -> {
                        if (op.name.isBlank()) return
                        val occurrence = nextOccurrence(target, op.name)
                        val segment = ScenePathSegment(op.name, occurrence)
                        target.children[segment] = EvaluatedNode(
                            pose = op.pose?.copy(),
                            enabled = op.enabled,
                            authoredId = op.id,
                        )
                    }

                    is PrefabOp.MountPrefab -> {
                        if (op.name.isBlank()) return
                        val occurrence = nextOccurrence(target, op.name)
                        val segment = ScenePathSegment(op.name, occurrence)
                        target.children[segment] = EvaluatedNode(
                            pose = op.pose?.copy(),
                            enabled = op.enabled,
                            source = op.prefab,
                            authoredId = op.id,
                        )
                    }

                    is PrefabOp.SetPose -> target.pose = op.pose.copy()
                    is PrefabOp.SetEnabled -> target.enabled = op.enabled
                    is PrefabOp.SetComponent -> {
                        target.removedComponents.remove(op.id)
                        target.components[op.id] = op.component.copy()
                    }
                    is PrefabOp.RemoveComponent -> {
                        target.removedComponents += op.id
                        if (target.components.remove(op.id) == null && !allowDeferOnPending) {
                            diagnostics += PrefabDiagnostic(
                                layerId,
                                opIndex,
                                op,
                                PrefabDiagnosticKind.MISSING_COMPONENT,
                                "Prefab '$layerId' removes missing component ${op.id} at $targetPath",
                            )
                        }
                    }

                    is PrefabOp.SetSource -> {
                        val nextSource = op.source?.takeIf(String::isNotBlank)
                        if (target.source != nextSource) {
                            target.source = nextSource
                            target.mountedOps.clear()
                        }
                    }
                }
            }

            is WalkResult.EnteredMount -> {
                val host = walk.mountNode
                val relativeOp = rerootOp(op, walk.remainingPath)
                val scratch = mountedScratch.getOrPut(host) {
                    val mountId = host.source?.let(ScenePrefabs::parse)
                    val mountPrefab = mountId?.let { ScenePrefabs.get(it, side) }
                    if (mountPrefab == null) {
                        diagnostics += PrefabDiagnostic(
                            layerId,
                            opIndex,
                            op,
                            PrefabDiagnosticKind.MISSING_BASE,
                            "Missing mounted prefab '${host.source}' while targeting $targetPath",
                        )
                        EvaluatedPrefab(EvaluatedNode(), emptyList(), emptySet(), pending = false)
                    } else {
                        evaluate(mountPrefab, host.source.orEmpty(), ancestorIds, side)
                    }
                }
                if (scratch.pending) {
                    host.mountedOps += relativeOp
                } else {
                    applyLayerOp(
                        scratch.root,
                        relativeOp,
                        layerId,
                        opIndex,
                        allowDeferOnPending = false,
                        ancestorIds = ancestorIds,
                        side = side,
                        mountedScratch = mountedScratch,
                        diagnostics = diagnostics,
                    )
                    host.mountedOps += relativeOp
                }
            }

            WalkResult.Missing -> {
                if (!allowDeferOnPending) {
                    diagnostics += PrefabDiagnostic(
                        layerId,
                        opIndex,
                        op,
                        PrefabDiagnosticKind.MISSING_TARGET_NODE,
                        "Prefab '$layerId' targets missing node $targetPath",
                    )
                }
            }
        }
    }

    private sealed interface WalkResult {
        data class Found(val node: EvaluatedNode) : WalkResult
        data class EnteredMount(val mountNode: EvaluatedNode, val remainingPath: List<ScenePathSegment>) : WalkResult
        data object Missing : WalkResult
    }

    private fun resolveInEvaluated(root: EvaluatedNode, path: List<ScenePathSegment>): WalkResult {
        var current = root
        for (i in path.indices) {
            val seg = path[i]
            val child = current.children[seg]
            if (child != null) {
                current = child
            } else if (!current.source.isNullOrBlank()) {
                return WalkResult.EnteredMount(current, path.subList(i, path.size))
            } else {
                return WalkResult.Missing
            }
        }
        return if (!current.source.isNullOrBlank() && path.isNotEmpty()) {
            // Ops directly on the MountPrefab holder itself apply via WalkResult.Found.
            WalkResult.Found(current)
        } else {
            WalkResult.Found(current)
        }
    }

    private fun rerootOp(op: PrefabOp, relativePath: List<ScenePathSegment>): PrefabOp = when (op) {
        is PrefabOp.AddNode -> op.copy(parent = relativePath)
        is PrefabOp.MountPrefab -> op.copy(parent = relativePath)
        is PrefabOp.SetPose -> op.copy(path = relativePath)
        is PrefabOp.SetEnabled -> op.copy(path = relativePath)
        is PrefabOp.SetComponent -> op.copy(path = relativePath)
        is PrefabOp.RemoveComponent -> op.copy(path = relativePath)
        is PrefabOp.SetSource -> op.copy(path = relativePath)
    }

    private fun nextOccurrence(parent: EvaluatedNode, name: String): Int =
        (parent.children.keys.asSequence().filter { it.name == name }.maxOfOrNull { it.occurrence } ?: 0) + 1

    fun mount(owner: SceneObject, evaluated: EvaluatedPrefab) {
        for (diag in evaluated.diagnostics) {
            HollowEngine.LOGGER.warn("{}", diag.message)
        }
        owner.resolvedDependencies = evaluated.dependencies
        owner.sourceReady = !evaluated.pending
        mountNode(owner, evaluated.root, applyPlacement = false, selfRoot = owner)
        if (owner.sourceReady) {
            owner.pendingSourceOps?.let { ops ->
                applyDefaultOps(owner, ops)
            }
            SceneTreeData.applyDeferredOverrides(owner, owner.deferredSyncOnly)
            owner.deferredSyncOnly = false
        }
    }

    /** Mounts relative operations overriding children inside a nested [MountPrefab] holder. */
    internal fun applyDefaultOps(holder: SceneObject, ops: List<PrefabOp>) {
        if (ops.isEmpty() || holder.isRemoved || holder.scene.isClosed) return
        val scratch = EvaluatedNode()
        val mountedScratch = HashMap<EvaluatedNode, EvaluatedPrefab>()
        val diagnostics = ArrayList<PrefabDiagnostic>()
        // Index existing imported children so nested SetComponent/SetPose/AddNode can resolve them.
        fun seedFromScene(sceneNode: SceneObject, evalNode: EvaluatedNode) {
            for (child in sceneNode.children) {
                if (!child.isPersistent || child.createdId != null) continue
                val occ = child.importedOccurrence ?: continue
                val seg = ScenePathSegment(child.name, occ)
                val next = EvaluatedNode(
                    source = child.sceneSource?.location,
                )
                for ((cid, comp) in child.persistedComponents()) {
                    SceneComponentData.encode(comp, child.persistedComponentEnabled(cid), syncOnly = false)?.let {
                        next.components[cid] = it
                    }
                }
                evalNode.children[seg] = next
                if (child.sceneSource == null) seedFromScene(child, next)
            }
        }
        seedFromScene(holder, scratch)

        for ((index, op) in ops.withIndex()) {
            applyLayerOp(
                scratch,
                op,
                holder.name,
                index,
                allowDeferOnPending = false,
                ancestorIds = emptySet(),
                side = holder.scene.context.side,
                mountedScratch = mountedScratch,
                diagnostics = diagnostics,
            )
        }
        for (diag in diagnostics) {
            HollowEngine.LOGGER.warn("{}", diag.message)
        }
        applyOverlayToScene(holder, scratch, selfRoot = holder.enclosingSourceRoot())
    }

    internal fun readComponentResolvingSelf(rawTag: CompoundTag, selfRoot: SceneObject): SceneComponentData.Value? {
        val tag = (rawTag.get("data") as? CompoundTag)?.let {
            rawTag.copy().also { copy ->
                PrefabOpEditor.remapSelfAddresses(copy.getCompound("data"), selfRoot.address, emptyMap())
            }
        } ?: rawTag
        return runCatching { SceneComponentData.readPrefab(tag) }.getOrNull()
    }

    private fun applyOverlayToScene(target: SceneObject, node: EvaluatedNode, selfRoot: SceneObject) {
        for (removedId in node.removedComponents) {
            target.removeDefaultComponent(removedId)
        }
        for ((id, rawTag) in node.components) {
            val value = readComponentResolvingSelf(rawTag, selfRoot) ?: continue
            if (!target.accepts(value.data)) continue
            if (target.defaultComponentEntry(id)?.let { it.value == value.data && it.enabled == value.enabled } != true) {
                target.setDefaultComponent(id, value.data, value.enabled)
            }
        }
        for ((segment, childEval) in node.children) {
            val existing = target.importedChild(segment)
            val child = existing ?: target.importModelChild(segment)
            childEval.pose?.let { SceneTreeData.readPose(it)?.let(child::setDefaultRestTransform) }
            childEval.enabled?.let(child::setDefaultEnabled)
            if (childEval.source != null) {
                val src = SceneSource(childEval.source!!)
                val nextOps = childEval.mountedOps.takeIf { it.isNotEmpty() }?.toList()
                child.sourceManagedSources = true
                child.pendingSourceOps = nextOps
                if (child.sceneSource != src) {
                    child.setSceneSource(src)
                } else if (nextOps != null) {
                    child.reloadSceneSource()
                }
            }
            applyOverlayToScene(child, childEval, selfRoot)
        }
    }

    private fun mountNode(target: SceneObject, node: EvaluatedNode, applyPlacement: Boolean, selfRoot: SceneObject) {
        if (applyPlacement) {
            if (target.createdId == null) {
                val pose = node.pose?.let { SceneTreeData.readPose(it) }
                if (pose != null || target.defaultRestTransform != null) {
                    target.setDefaultRestTransform(pose)
                }
            }
            target.setDefaultEnabled(node.enabled ?: true)

            val desiredSource = node.source?.let(::SceneSource)
            if (desiredSource != null) {
                target.sourceManagedSources = true
                target.pendingSourceOps = node.mountedOps.takeIf { it.isNotEmpty() }?.toList()
                if (target.sceneSource != desiredSource) {
                    target.setSceneSource(desiredSource)
                } else {
                    target.reloadSceneSource()
                }
            } else if (target.sourceManagedSources) {
                target.sourceManagedSources = false
                target.pendingSourceOps = null
                target.setSceneSource(null)
            }
        }

        val retainedChildren = LinkedHashSet<SceneObject>()
        for ((segment, childEval) in node.children) {
            val child = target.importedChild(segment) ?: target.importModelChild(segment)
            mountNode(child, childEval, applyPlacement = true, selfRoot = selfRoot)
            retainedChildren += child
        }
        val previousChildren = if (applyPlacement) target.enclosingImportedChildren else target.sourceImportedChildren
        previousChildren?.toList()?.forEach { oldChild ->
            if (oldChild !in retainedChildren && !oldChild.isRemoved) oldChild.remove()
        }
        val storedChildren = retainedChildren.takeIf { it.isNotEmpty() }
        if (applyPlacement) target.enclosingImportedChildren = storedChildren
        else target.sourceImportedChildren = storedChildren

        val retainedDefaults = LinkedHashSet<UUID>()
        for ((id, rawTag) in node.components) {
            val value = readComponentResolvingSelf(rawTag, selfRoot) ?: continue
            if (!target.accepts(value.data)) continue
            target.setDefaultComponent(id, value.data, value.enabled)
            retainedDefaults += id
        }
        val previousDefaults = if (applyPlacement) target.enclosingDefaultComponents else target.sourceDefaultComponents
        previousDefaults?.toList()?.forEach { oldId ->
            if (oldId !in retainedDefaults) target.removeDefaultComponent(oldId)
        }
        val storedDefaults = retainedDefaults.takeIf { it.isNotEmpty() }
        if (applyPlacement) target.enclosingDefaultComponents = storedDefaults
        else target.sourceDefaultComponents = storedDefaults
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
        val extra = PrefabOpApplier.applyAuthoredOpsForEditor(owner, prefab, deferMissing = basePending)
        diagnostics += extra
        return diagnostics
    }
}

internal object PrefabOpApplier {
    fun applyAuthoredOpsForEditor(
        owner: SceneObject,
        prefab: ScenePrefab,
        deferMissing: Boolean = false,
    ): List<PrefabDiagnostic> {
        val diagnostics = ArrayList<PrefabDiagnostic>()
        val createdByPath = HashMap<List<ScenePathSegment>, SceneObject>()
        for ((index, op) in prefab.ops.withIndex()) {
            when (op) {
                is PrefabOp.AddNode -> {
                    val parent = resolveNode(owner, op.parent, createdByPath)
                    if (parent == null) {
                        if (!isAwaitingPendingSource(owner, op.parent, createdByPath, deferMissing)) {
                            diagnostics += PrefabDiagnostic(
                                "<editor>",
                                index,
                                op,
                                PrefabDiagnosticKind.MISSING_TARGET_NODE,
                                "Missing parent ${op.parent}",
                            )
                        }
                        continue
                    }
                    val child = parent.children.firstOrNull { it.createdId == op.id }
                        ?: parent.create(uniqueChildName(parent, op.name), op.id)
                    op.pose?.let { SceneTreeData.readPose(it)?.let(child.localTransform::set) }
                    child.setEnabled(op.enabled)
                    createdByPath[op.parent + ScenePathSegment(child.name, 1)] = child
                }

                is PrefabOp.MountPrefab -> {
                    val parent = resolveNode(owner, op.parent, createdByPath)
                    if (parent == null) {
                        if (!isAwaitingPendingSource(owner, op.parent, createdByPath, deferMissing)) {
                            diagnostics += PrefabDiagnostic(
                                "<editor>",
                                index,
                                op,
                                PrefabDiagnosticKind.MISSING_TARGET_NODE,
                                "Missing parent ${op.parent}",
                            )
                        }
                        continue
                    }
                    val child = parent.children.firstOrNull { it.createdId == op.id }
                        ?: parent.create(uniqueChildName(parent, op.name), op.id)
                    op.pose?.let { SceneTreeData.readPose(it)?.let(child.localTransform::set) }
                    child.setEnabled(op.enabled)
                    child.setSceneSource(SceneSource(op.prefab))
                    createdByPath[op.parent + ScenePathSegment(child.name, 1)] = child
                }

                is PrefabOp.SetPose -> {
                    val target = resolveNode(owner, op.path, createdByPath)
                    if (target == null) {
                        if (!isAwaitingPendingSource(owner, op.path, createdByPath, deferMissing)) {
                            diagnostics += PrefabDiagnostic(
                                "<editor>",
                                index,
                                op,
                                PrefabDiagnosticKind.MISSING_TARGET_NODE,
                                "Missing node ${op.path}",
                            )
                        }
                        continue
                    }
                    val pose = SceneTreeData.readPose(op.pose) ?: continue
                    if (target.createdId == null) target.setImportedRestTransform(pose)
                    else target.localTransform.set(pose)
                }

                is PrefabOp.SetEnabled -> {
                    val target = resolveNode(owner, op.path, createdByPath)
                    if (target == null) {
                        if (!isAwaitingPendingSource(owner, op.path, createdByPath, deferMissing)) {
                            diagnostics += PrefabDiagnostic(
                                "<editor>",
                                index,
                                op,
                                PrefabDiagnosticKind.MISSING_TARGET_NODE,
                                "Missing node ${op.path}",
                            )
                        }
                        continue
                    }
                    target.setEnabled(op.enabled)
                }

                is PrefabOp.SetComponent -> {
                    val target = resolveNode(owner, op.path, createdByPath)
                    if (target == null) {
                        if (!isAwaitingPendingSource(owner, op.path, createdByPath, deferMissing)) {
                            diagnostics += PrefabDiagnostic(
                                "<editor>",
                                index,
                                op,
                                PrefabDiagnosticKind.MISSING_TARGET_NODE,
                                "Missing node ${op.path}",
                            )
                        }
                        continue
                    }
                    val remapped = op.component.copy()
                    (remapped.get("data") as? CompoundTag)?.let { data ->
                        val childIds = createdByPath.mapNotNull { (p, node) -> node.createdId?.let { p to it } }.toMap()
                        PrefabOpEditor.remapSelfAddresses(data, owner.address, childIds)
                    }
                    val value = runCatching { SceneComponentData.readPrefab(remapped) }.getOrNull() ?: continue
                    if (target.accepts(value.data)) SceneComponentData.put(target, op.id, value)
                }

                is PrefabOp.RemoveComponent -> {
                    val target = resolveNode(owner, op.path, createdByPath)
                    if (target == null) {
                        if (!isAwaitingPendingSource(owner, op.path, createdByPath, deferMissing)) {
                            diagnostics += PrefabDiagnostic(
                                "<editor>",
                                index,
                                op,
                                PrefabDiagnosticKind.MISSING_TARGET_NODE,
                                "Missing node ${op.path}",
                            )
                        }
                        continue
                    }
                    if (!target.detach(op.id) && !isAwaitingPendingSource(owner, op.path, createdByPath, deferMissing)) {
                        diagnostics += PrefabDiagnostic(
                            "<editor>",
                            index,
                            op,
                            PrefabDiagnosticKind.MISSING_COMPONENT,
                            "Missing component ${op.id}",
                        )
                    }
                }

                is PrefabOp.SetSource -> {
                    val target = resolveNode(owner, op.path, createdByPath)
                    if (target == null) {
                        if (!isAwaitingPendingSource(owner, op.path, createdByPath, deferMissing)) {
                            diagnostics += PrefabDiagnostic(
                                "<editor>",
                                index,
                                op,
                                PrefabDiagnosticKind.MISSING_TARGET_NODE,
                                "Missing node ${op.path}",
                            )
                        }
                        continue
                    }
                    val nextSource = op.source?.takeIf(String::isNotBlank)?.let(::SceneSource)
                    if (!target.isSynthetic && (nextSource == null || !target.hasSourceCycle(nextSource))) {
                        target.setSceneSource(nextSource)
                    }
                }
            }
        }
        return diagnostics
    }

    private fun isAwaitingPendingSource(
        owner: SceneObject,
        path: List<ScenePathSegment>,
        createdByPath: Map<List<ScenePathSegment>, SceneObject>,
        deferMissing: Boolean,
    ): Boolean {
        if (deferMissing) return true
        var current: SceneObject = owner
        for (len in 1..path.size) {
            val prefix = path.subList(0, len)
            val next = createdByPath[prefix] ?: current.resolveRelative(listOf(path[len - 1])) ?: return false
            if (next.sceneSource != null && !next.sourceReady) return true
            current = next
        }
        return false
    }

    private fun resolveNode(
        owner: SceneObject,
        path: List<ScenePathSegment>,
        createdByPath: Map<List<ScenePathSegment>, SceneObject>,
    ): SceneObject? {
        if (path.isEmpty()) return owner
        createdByPath[path]?.let { return it }
        return owner.resolveRelative(path)
    }

    internal fun uniqueChildName(parent: SceneObject, preferred: String, persistent: Boolean = true): String {
        val names = parent.children.filter { it.isPersistent == persistent }.mapTo(HashSet()) { it.name }
        if (preferred !in names) return preferred
        var suffix = 2
        while ("$preferred ($suffix)" in names) suffix++
        return "$preferred ($suffix)"
    }
}

/** Editor manipulation helpers for explicit [PrefabOp] lists and [SceneAddress.SELF] normalization. */
internal object PrefabOpEditor {
    fun relativePath(root: SceneObject, node: SceneObject): List<ScenePathSegment> {
        val segments = ArrayList<ScenePathSegment>()
        var current: SceneObject? = node
        while (current != null && current !== root) {
            if (!current.isSynthetic) {
                val occ = current.importedOccurrence ?: 1
                segments += ScenePathSegment(current.name, occ)
            }
            current = current.physicalParent
        }
        require(current === root) { "Node '${node.name}' is outside prefab root '${root.name}'" }
        return segments.asReversed()
    }

    fun applySceneEdit(prefab: ScenePrefab, root: SceneObject, edit: SceneEdit): ScenePrefab {
        val targetNode = root.resolveEditTarget(edit.target) ?: return prefab
        val path = relativePath(root, targetNode)
        return when (edit) {
            is SceneEdit.Source -> if (targetNode === root) {
                prefab.withBase(edit.after?.location)
            } else {
                setSource(prefab, targetNode, path, edit.after?.location)
            }

            is SceneEdit.Pose -> {
                val after = edit.after ?: return resetPose(prefab, path)
                setPoseTag(prefab, path, after)
            }

            is SceneEdit.Enable -> setEnabled(prefab, path, edit.after)

            is SceneEdit.Component -> {
                val after = edit.after
                if (after != null) setComponent(prefab, path, edit.id, after)
                else removeComponent(prefab, targetNode, path, edit.id)
            }

            is SceneEdit.Branch -> {
                if (edit.after == null) {
                    val childNode = targetNode.scene.resolve(SceneAddress(edit.id))
                    val childPath = childNode?.let { relativePath(root, it) }
                    removeNode(prefab, edit.id, childPath)
                } else {
                    val branch = edit.after
                    val childName = branch.getString("name")
                    val nestedSource = SceneTreeData.readSource(branch)
                    val pose = branch.get("pose") as? CompoundTag
                    val enabled = !branch.contains("enabled") || branch.getBoolean("enabled")
                    val createdOp: PrefabOp = if (nestedSource != null) {
                        PrefabOp.MountPrefab(path, childName, nestedSource.location, pose, enabled, edit.id)
                    } else {
                        PrefabOp.AddNode(path, childName, pose, enabled, edit.id)
                    }
                    val collected = ArrayList<PrefabOp>()
                    collected += createdOp
                    val childFullPath = path + ScenePathSegment(childName, 1)
                    ScenePrefab.collectOpsFromTag(childFullPath, branch, collected, includePlacement = false)
                    prefab.withOps(prefab.ops + collected)
                }
            }

            is SceneEdit.Rename -> {
                val id = targetNode.createdId ?: return prefab
                if (targetNode === root) return prefab
                renameNode(prefab, path, id, edit.after)
            }

            is SceneEdit.Move -> {
                val id = targetNode.createdId ?: return prefab
                if (targetNode === root) return prefab
                val newParent = root.resolveEditTarget(edit.after) ?: return prefab
                moveNode(prefab, path, relativePath(root, newParent), id, targetNode.name)
            }
        }
    }

    fun setPose(prefab: ScenePrefab, path: List<ScenePathSegment>, pose: TrsTransformF): ScenePrefab =
        setPoseTag(prefab, path, SceneTreeData.writePose(pose))

    private fun setPoseTag(prefab: ScenePrefab, path: List<ScenePathSegment>, poseTag: CompoundTag): ScenePrefab =
        setOp(prefab, PrefabOp.SetPose(path, poseTag)) { it is PrefabOp.SetPose && it.path == path }

    fun setEnabled(prefab: ScenePrefab, path: List<ScenePathSegment>, enabled: Boolean): ScenePrefab =
        setOp(prefab, PrefabOp.SetEnabled(path, enabled)) { it is PrefabOp.SetEnabled && it.path == path }

    fun setSource(
        prefab: ScenePrefab,
        targetNode: SceneObject,
        path: List<ScenePathSegment>,
        source: String?,
    ): ScenePrefab {
        val normalized = source?.takeIf(String::isNotBlank)
        val createdId = targetNode.createdId
        val hasCreationOp = createdId != null && prefab.ops.any {
            (it is PrefabOp.AddNode && it.id == createdId) || (it is PrefabOp.MountPrefab && it.id == createdId)
        }
        if (hasCreationOp) {
            val updated = prefab.ops.mapNotNull { op ->
                when {
                    op is PrefabOp.SetSource && op.path == path -> null
                    op is PrefabOp.AddNode && op.id == createdId && normalized != null ->
                        PrefabOp.MountPrefab(op.parent, op.name, normalized, op.pose, op.enabled, op.id)
                    op is PrefabOp.MountPrefab && op.id == createdId && normalized != null ->
                        op.copy(prefab = normalized)
                    op is PrefabOp.MountPrefab && op.id == createdId ->
                        PrefabOp.AddNode(op.parent, op.name, op.pose, op.enabled, op.id)
                    else -> op
                }
            }
            return prefab.withOps(updated)
        }
        return setOp(prefab, PrefabOp.SetSource(path, normalized)) {
            it is PrefabOp.SetSource && it.path == path
        }
    }

    fun setComponent(prefab: ScenePrefab, path: List<ScenePathSegment>, id: UUID, encoded: CompoundTag): ScenePrefab {
        val cleaned = prefab.ops.filterNot {
            (it is PrefabOp.SetComponent && it.path == path && it.id == id) ||
                (it is PrefabOp.RemoveComponent && it.path == path && it.id == id)
        }
        return prefab.withOps(cleaned + PrefabOp.SetComponent(path, id, encoded.copy()))
    }

    fun removeComponent(
        prefab: ScenePrefab,
        targetNode: SceneObject,
        path: List<ScenePathSegment>,
        id: UUID,
    ): ScenePrefab {
        val hadOwnAdd = prefab.ops.any { it is PrefabOp.SetComponent && it.path == path && it.id == id }
        val hadInherited = targetNode.defaultComponentEntry(id) != null
        val withoutSet = prefab.ops.filterNot { it is PrefabOp.SetComponent && it.path == path && it.id == id }
        val nextOps = if (hadInherited || !hadOwnAdd) {
            withoutSet + PrefabOp.RemoveComponent(path, id)
        } else {
            withoutSet
        }
        return prefab.withOps(nextOps)
    }

    fun addNode(
        prefab: ScenePrefab,
        parentPath: List<ScenePathSegment>,
        id: UUID,
        name: String,
        pose: TrsTransformF? = null,
        enabled: Boolean = true,
    ): ScenePrefab = prefab.withOp(
        PrefabOp.AddNode(parentPath, name, pose?.let(SceneTreeData::writePose), enabled, id),
    )

    fun renameNode(
        prefab: ScenePrefab,
        oldPath: List<ScenePathSegment>,
        id: UUID,
        newName: String,
    ): ScenePrefab {
        val newPrefix = oldPath.dropLast(1) + ScenePathSegment(newName, 1)
        val updated = prefab.ops.map { op ->
            when {
                op is PrefabOp.AddNode && op.id == id -> op.copy(name = newName)
                op is PrefabOp.MountPrefab && op.id == id -> op.copy(name = newName)
                else -> replacePathPrefix(op, oldPath, newPrefix)
            }
        }
        return prefab.withOps(updated)
    }

    fun moveNode(
        prefab: ScenePrefab,
        oldPath: List<ScenePathSegment>,
        newParentPath: List<ScenePathSegment>,
        id: UUID,
        name: String,
    ): ScenePrefab {
        val newPrefix = newParentPath + ScenePathSegment(name, 1)
        val updated = prefab.ops.map { op ->
            when {
                op is PrefabOp.AddNode && op.id == id -> op.copy(parent = newParentPath)
                op is PrefabOp.MountPrefab && op.id == id -> op.copy(parent = newParentPath)
                else -> replacePathPrefix(op, oldPath, newPrefix)
            }
        }
        return prefab.withOps(updated)
    }

    fun removeNode(prefab: ScenePrefab, id: UUID, path: List<ScenePathSegment>?): ScenePrefab =
        removeSubtreeOps(prefab, id, path)

    fun resetPose(prefab: ScenePrefab, path: List<ScenePathSegment>): ScenePrefab =
        prefab.withOps(prefab.ops.filterNot { it is PrefabOp.SetPose && it.path == path })

    fun resetEnabled(prefab: ScenePrefab, path: List<ScenePathSegment>): ScenePrefab =
        prefab.withOps(prefab.ops.filterNot { it is PrefabOp.SetEnabled && it.path == path })

    fun resetComponent(prefab: ScenePrefab, path: List<ScenePathSegment>, id: UUID): ScenePrefab =
        prefab.withOps(
            prefab.ops.filterNot {
                (it is PrefabOp.SetComponent && it.path == path && it.id == id) ||
                    (it is PrefabOp.RemoveComponent && it.path == path && it.id == id)
            },
        )

    fun removeOp(prefab: ScenePrefab, index: Int): ScenePrefab {
        if (index !in prefab.ops.indices) return prefab
        return prefab.withOps(prefab.ops.filterIndexed { i, _ -> i != index })
    }

    fun rebindOp(prefab: ScenePrefab, index: Int, newPath: List<ScenePathSegment>): ScenePrefab {
        val op = prefab.ops.getOrNull(index) ?: return prefab
        val rebound = when (op) {
            is PrefabOp.AddNode -> op.copy(parent = newPath)
            is PrefabOp.MountPrefab -> op.copy(parent = newPath)
            is PrefabOp.SetPose -> op.copy(path = newPath)
            is PrefabOp.SetEnabled -> op.copy(path = newPath)
            is PrefabOp.SetComponent -> op.copy(path = newPath)
            is PrefabOp.RemoveComponent -> op.copy(path = newPath)
            is PrefabOp.SetSource -> op.copy(path = newPath)
        }
        return prefab.withOps(prefab.ops.mapIndexed { i, existing -> if (i == index) rebound else existing })
    }

    private inline fun setOp(prefab: ScenePrefab, next: PrefabOp, match: (PrefabOp) -> Boolean): ScenePrefab =
        prefab.withOps(prefab.ops.filterNot(match) + next)

    private fun removeSubtreeOps(prefab: ScenePrefab, id: UUID, path: List<ScenePathSegment>?): ScenePrefab =
        prefab.withOps(
            prefab.ops.filterNot { op ->
                (op is PrefabOp.AddNode && op.id == id) ||
                    (op is PrefabOp.MountPrefab && op.id == id) ||
                    (path != null && opAffectsSubtree(op, path))
            },
        )

    private fun opAffectsSubtree(op: PrefabOp, prefix: List<ScenePathSegment>): Boolean {
        val path = when (op) {
            is PrefabOp.AddNode -> op.parent
            is PrefabOp.MountPrefab -> op.parent
            is PrefabOp.SetPose -> op.path
            is PrefabOp.SetEnabled -> op.path
            is PrefabOp.SetComponent -> op.path
            is PrefabOp.RemoveComponent -> op.path
            is PrefabOp.SetSource -> op.path
        }
        return path.size >= prefix.size && path.subList(0, prefix.size) == prefix
    }

    internal fun replacePathPrefix(
        op: PrefabOp,
        oldPrefix: List<ScenePathSegment>,
        newPrefix: List<ScenePathSegment>,
    ): PrefabOp {
        fun remap(path: List<ScenePathSegment>): List<ScenePathSegment> =
            if (path.size >= oldPrefix.size && path.subList(0, oldPrefix.size) == oldPrefix) {
                newPrefix + path.subList(oldPrefix.size, path.size)
            } else {
                path
            }
        return when (op) {
            is PrefabOp.AddNode -> op.copy(parent = remap(op.parent))
            is PrefabOp.MountPrefab -> op.copy(parent = remap(op.parent))
            is PrefabOp.SetPose -> op.copy(path = remap(op.path))
            is PrefabOp.SetEnabled -> op.copy(path = remap(op.path))
            is PrefabOp.SetComponent -> op.copy(path = remap(op.path))
            is PrefabOp.RemoveComponent -> op.copy(path = remap(op.path))
            is PrefabOp.SetSource -> op.copy(path = remap(op.path))
        }
    }


    fun normalizeInternalAddresses(root: SceneObject, ops: List<PrefabOp>): List<PrefabOp> {
        val authoredPaths = collectAuthoredPaths(root, includeNestedSourceRoots = false)
        if (authoredPaths.isEmpty()) return ops
        return ops.map { op ->
            if (op !is PrefabOp.SetComponent) return@map op
            val componentCopy = op.component.copy()
            val ownerNode = root.resolveRelative(op.path)
            val useNestedScope = ownerNode != null && ownerNode !== root && ownerNode.enclosingSourceRoot() !== root
            val map = if (useNestedScope) {
                collectAuthoredPaths(ownerNode.enclosingSourceRoot(), includeNestedSourceRoots = true)
            } else {
                authoredPaths
            }
            rewriteAddresses(componentCopy.get("data")) { addressTag, instanceId, path ->
                val prefix = map[instanceId] ?: return@rewriteAddresses
                setAddressTag(addressTag, SceneAddress.SELF, prefix + path)
            }
            op.copy(component = componentCopy)
        }
    }

    private fun collectAuthoredPaths(
        root: SceneObject,
        includeNestedSourceRoots: Boolean,
    ): Map<UUID, List<ScenePathSegment>> {
        val result = HashMap<UUID, List<ScenePathSegment>>()
        root.createdId?.let { result[it] = emptyList() }
        fun walk(node: SceneObject, prefix: List<ScenePathSegment>) {
            for (child in node.children) {
                if (!child.isPersistent) continue
                val id = child.createdId
                if (id != null) {
                    val path = prefix + ScenePathSegment(child.name, 1)
                    result[id] = path
                    if (child.sceneSource == null || includeNestedSourceRoots) walk(child, path)
                } else {
                    val occ = child.importedOccurrence ?: continue
                    walk(child, prefix + ScenePathSegment(child.name, occ))
                }
            }
        }
        walk(root, emptyList())
        return result
    }

    fun remapSelfAddresses(
        data: CompoundTag,
        targetAddress: SceneAddress,
        childIdsByPath: Map<List<ScenePathSegment>, UUID>,
    ) {
        rewriteAddresses(data) { addressTag, instanceId, path ->
            if (instanceId != SceneAddress.SELF) return@rewriteAddresses
            val remapped = resolveRemappedTarget(targetAddress, path, childIdsByPath)
            setAddressTag(addressTag, remapped.instanceId, remapped.importedPath)
        }
    }

    internal fun remapAddressInstance(tag: CompoundTag, from: UUID, to: UUID) {
        if (from == to) return
        rewriteAddresses(tag) { addressTag, instanceId, path ->
            if (instanceId == from) setAddressTag(addressTag, to, path)
        }
    }

    private fun resolveRemappedTarget(
        targetAddress: SceneAddress,
        relativePath: List<ScenePathSegment>,
        childIdsByPath: Map<List<ScenePathSegment>, UUID>,
    ): SceneAddress {
        for (len in relativePath.size downTo 1) {
            val prefix = relativePath.subList(0, len)
            val createdId = childIdsByPath[prefix]
            if (createdId != null) {
                return SceneAddress(createdId, relativePath.subList(len, relativePath.size))
            }
        }
        return SceneAddress(targetAddress.instanceId, targetAddress.importedPath + relativePath)
    }

    private fun rewriteAddresses(
        tag: Tag?,
        transform: (addressTag: CompoundTag, instanceId: UUID, importedPath: List<ScenePathSegment>) -> Unit,
    ) {
        when (tag) {
            is CompoundTag -> {
                readAddressTag(tag)?.let { (instanceId, path) ->
                    transform(tag, instanceId, path)
                    return
                }
                for (key in tag.allKeys) rewriteAddresses(tag.get(key), transform)
            }

            is ListTag -> {
                for (i in 0 until tag.size) rewriteAddresses(tag.get(i), transform)
            }
        }
    }

    private fun readAddressTag(tag: CompoundTag): Pair<UUID, List<ScenePathSegment>>? {
        if (!tag.contains("instanceId", Tag.TAG_COMPOUND.toInt())) return null
        if (!tag.allKeys.all { it == "instanceId" || it == "importedPath" }) return null
        val uuidTag = tag.getCompound("instanceId")
        if (uuidTag.allKeys.size != 2 || !uuidTag.contains("most", Tag.TAG_LONG.toInt()) || !uuidTag.contains(
                "least",
                Tag.TAG_LONG.toInt(),
            )
        ) return null
        val instanceId = UUID(uuidTag.getLong("most"), uuidTag.getLong("least"))
        val path = tag.get("importedPath")?.let { raw ->
            runCatching { NBTFormat.deserialize(SceneTreeData.importedPathSerializer, raw) }.getOrNull()
        }.orEmpty()
        return instanceId to path
    }

    private fun setAddressTag(tag: CompoundTag, instanceId: UUID, path: List<ScenePathSegment>) {
        tag.put("instanceId", CompoundTag().apply {
            putLong("most", instanceId.mostSignificantBits)
            putLong("least", instanceId.leastSignificantBits)
        })
        tag.put("importedPath", NBTFormat.serialize(SceneTreeData.importedPathSerializer, path))
    }
}
