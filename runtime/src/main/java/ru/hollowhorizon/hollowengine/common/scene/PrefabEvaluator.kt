package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import java.util.*

internal class EvaluatedNode(
    var pose: CompoundTag? = null,
    var enabled: Boolean? = null,
    var source: String? = null,
    val components: LinkedHashMap<UUID, CompoundTag> = LinkedHashMap(),
    val sceneComponents: LinkedHashMap<UUID, CompoundTag> = LinkedHashMap(),
    val removedSceneComponents: LinkedHashSet<UUID> = LinkedHashSet(),
    val removedComponents: LinkedHashSet<UUID> = LinkedHashSet(),
    val children: LinkedHashMap<String, EvaluatedNode> = LinkedHashMap(),
    val mountedOps: MutableList<PrefabOp> = ArrayList(),
    val inheritedComponents: Set<UUID> = emptySet(),
)

internal data class EvaluatedPrefab(
    val root: EvaluatedNode,
    val diagnostics: List<PrefabDiagnostic>,
    val dependencies: Set<ResourceLocation>,
    val pending: Boolean,
    val definitions: List<ScenePrefab> = emptyList(),
) {
    val ownerType get() = definitions.firstOrNull()?.ownerType ?: PrefabOwner.OBJECT
}

/** Pure inheritance and composition evaluator for [ScenePrefab] (`base + ops`), independent of live scene nodes. */
internal object PrefabEvaluator {
    private data class Layer(val id: String, val prefab: ScenePrefab)

    private sealed interface WalkResult {
        data class Found(val node: EvaluatedNode) : WalkResult
        data class EnteredMount(val mountNode: EvaluatedNode, val remainingPath: List<String>) : WalkResult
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
            if (basePrefab.ownerType != prefab.ownerType) {
                diagnostics += PrefabDiagnostic(selfId, -1, null, PrefabDiagnosticKind.INVALID_DATA,
                    "Base '$baseId' targets ${basePrefab.ownerType}, expected ${prefab.ownerType}")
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
                    op = if (layer.prefab.ownerType == PrefabOwner.SCENE) op.forSceneOwner() else op,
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
        return EvaluatedPrefab(root, diagnostics, dependencies, pending, layers.map { it.prefab })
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
                walk.node, op, layerId, opIndex, allowDeferOnPending, targetPath, mountedScratch, diagnostics,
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
        targetPath: List<String>,
        mountedScratch: MutableMap<EvaluatedNode, EvaluatedPrefab>,
        diagnostics: MutableList<PrefabDiagnostic>,
    ) {
        when (op) {
            is PrefabOp.AddNode -> {
                if (op.name.isBlank()) return
                target.children[op.name] = EvaluatedNode(
                    pose = op.pose?.copy(),
                    enabled = op.enabled,
                    source = op.source,
                )
            }

            is PrefabOp.SetPose -> target.pose = op.pose.copy()
            is PrefabOp.SetEnabled -> target.enabled = op.enabled
            is PrefabOp.SetComponent -> {
                if (op.targetsScene) {
                    target.removedSceneComponents.remove(op.id)
                    target.sceneComponents[op.id] = op.component
                } else {
                    target.removedComponents.remove(op.id)
                    target.components[op.id] = op.component
                }
            }

            is PrefabOp.RemoveComponent -> {
                val scene = op.isScene || (op.id !in target.components && target.sceneComponents[op.id]?.requiresSceneOwner() == true)
                val removed = if (scene) target.removedSceneComponents else target.removedComponents
                val components = if (scene) target.sceneComponents else target.components
                val inherited = removed.add(op.id) && op.id in target.inheritedComponents
                if (components.remove(op.id) == null && !inherited && !allowDeferOnPending) {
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
                    mountedScratch.remove(target)
                }
            }
        }
    }

    private fun resolveInEvaluated(root: EvaluatedNode, path: List<String>): WalkResult {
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
}
