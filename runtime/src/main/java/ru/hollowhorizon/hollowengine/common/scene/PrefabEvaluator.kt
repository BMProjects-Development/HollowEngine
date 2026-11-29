package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import java.util.*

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

/** Pure inheritance and composition evaluator for [ScenePrefab] (`base + ops`), independent of live scene nodes. */
internal object PrefabEvaluator {
    private data class Layer(val id: String, val prefab: ScenePrefab)

    private sealed interface WalkResult {
        data class Found(val node: EvaluatedNode) : WalkResult
        data class EnteredMount(val mountNode: EvaluatedNode, val remainingPath: List<ScenePathSegment>) : WalkResult
        data object Missing : WalkResult
    }

    fun evaluate(
        prefab: ScenePrefab,
        selfId: String = "<inline>",
        ancestorIds: Set<ResourceLocation> = emptySet(),
        side: LogicalSide = LogicalSide.SERVER,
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
        val childAncestors = ancestorIds + dependencies
        for (layer in layers.asReversed()) {
            val layerPending = layer.prefab.pending
            for ((index, op) in layer.prefab.ops.withIndex()) {
                applyLayerOp(
                    root = root,
                    op = op,
                    layerId = layer.id,
                    opIndex = index,
                    allowDeferOnPending = pending && !layerPending,
                    ancestorIds = childAncestors,
                    side = side,
                    mountedScratch = mountedScratch,
                    diagnostics = diagnostics,
                )
            }
        }
        return EvaluatedPrefab(root, diagnostics, dependencies, pending)
    }

    internal fun applyOverlayOps(
        seed: EvaluatedNode,
        ops: List<PrefabOp>,
        layerId: String,
        side: LogicalSide,
    ): List<PrefabDiagnostic> {
        val mountedScratch = HashMap<EvaluatedNode, EvaluatedPrefab>()
        val diagnostics = ArrayList<PrefabDiagnostic>()
        for ((index, op) in ops.withIndex()) {
            applyLayerOp(
                root = seed,
                op = op,
                layerId = layerId,
                opIndex = index,
                allowDeferOnPending = false,
                ancestorIds = emptySet(),
                side = side,
                mountedScratch = mountedScratch,
                diagnostics = diagnostics,
            )
        }
        return diagnostics
    }

    fun mount(owner: SceneObject, evaluated: EvaluatedPrefab) = PrefabOpApplier.mount(owner, evaluated)

    internal fun applyDefaultOps(holder: SceneObject, ops: List<PrefabOp>) =
        PrefabOpApplier.applyDefaultOps(holder, ops)

    internal fun readComponentResolvingSelf(rawTag: CompoundTag, selfRoot: SceneObject): SceneComponentData.Value? =
        PrefabOpApplier.readComponentResolvingSelf(rawTag, selfRoot)

    fun mountForEditing(owner: SceneObject, prefab: ScenePrefab): List<PrefabDiagnostic> =
        PrefabOpApplier.mountForEditing(owner, prefab)

    private fun applyLayerOp(
        root: EvaluatedNode,
        op: PrefabOp,
        layerId: String,
        opIndex: Int,
        allowDeferOnPending: Boolean,
        ancestorIds: Set<ResourceLocation>,
        side: LogicalSide,
        mountedScratch: MutableMap<EvaluatedNode, EvaluatedPrefab>,
        diagnostics: MutableList<PrefabDiagnostic>,
    ) {
        val targetPath = op.targetPath
        when (val walk = resolveInEvaluated(root, targetPath)) {
            is WalkResult.Found -> applyToEvaluatedNode(
                walk.node, op, layerId, opIndex, allowDeferOnPending, targetPath, diagnostics,
            )

            is WalkResult.EnteredMount -> {
                val host = walk.mountNode
                val relativeOp = op.reroot(walk.remainingPath)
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
                if (!scratch.pending) {
                    applyLayerOp(
                        root = scratch.root,
                        op = relativeOp,
                        layerId = layerId,
                        opIndex = opIndex,
                        allowDeferOnPending = false,
                        ancestorIds = ancestorIds,
                        side = side,
                        mountedScratch = mountedScratch,
                        diagnostics = diagnostics,
                    )
                }
                host.mountedOps += relativeOp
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

    private fun applyToEvaluatedNode(
        target: EvaluatedNode,
        op: PrefabOp,
        layerId: String,
        opIndex: Int,
        allowDeferOnPending: Boolean,
        targetPath: List<ScenePathSegment>,
        diagnostics: MutableList<PrefabDiagnostic>,
    ) {
        when (op) {
            is PrefabOp.AddNode -> {
                if (op.name.isBlank()) return
                val segment = ScenePathSegment(op.name, nextOccurrence(target, op.name))
                target.children[segment] = EvaluatedNode(
                    pose = op.pose?.copy(),
                    enabled = op.enabled,
                    authoredId = op.id,
                )
            }

            is PrefabOp.MountPrefab -> {
                if (op.name.isBlank()) return
                val segment = ScenePathSegment(op.name, nextOccurrence(target, op.name))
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

    private fun resolveInEvaluated(root: EvaluatedNode, path: List<ScenePathSegment>): WalkResult {
        var current = root
        for (i in path.indices) {
            val child = current.children[path[i]]
            if (child != null) {
                current = child
            } else if (!current.source.isNullOrBlank()) {
                return WalkResult.EnteredMount(current, path.subList(i, path.size))
            } else {
                return WalkResult.Missing
            }
        }
        return WalkResult.Found(current)
    }

    private fun nextOccurrence(parent: EvaluatedNode, name: String): Int =
        (parent.children.keys.asSequence().filter { it.name == name }.maxOfOrNull { it.occurrence } ?: 0) + 1
}
