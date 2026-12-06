package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.common.scene.pose.clearTransientPose
import ru.hollowhorizon.hollowengine.common.scene.pose.setTransientPose
import ru.hollowhorizon.hollowengine.common.utils.math.*
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import kotlin.collections.ArrayDeque

/** One explicit cycle detected among [ChildOf] and hierarchy dependencies. */
data class ChildOfCycle(val nodes: List<SceneObject>) {
    fun describe(): String = nodes.joinToString(" -> ") { node ->
        if (node.isRemoved) node.name else "${node.name}(${node.address.instanceId.toString().take(8)})"
    }
}

/** Diagnostic summary returned from evaluating [ChildOf]s on a scene. */
data class SceneConstraintReport(
    val evaluatedCount: Int = 0,
    val cycles: List<ChildOfCycle> = emptyList(),
) {
    val hasCycles: Boolean get() = cycles.isNotEmpty()

    companion object {
        val EMPTY = SceneConstraintReport()
    }
}

/** Per-scene runtime tracking for [ChildOf] cleanup and cycle log deduplication. */
internal class SceneConstraintState : AutoCloseable {
    val appliedNodes: MutableSet<SceneObject> = Collections.newSetFromMap(IdentityHashMap())
    val loggedCycles: MutableSet<String> = HashSet()
    var lastReport: SceneConstraintReport = SceneConstraintReport.EMPTY

    val hasAppliedNodes: Boolean get() = appliedNodes.isNotEmpty()

    override fun close() {
        appliedNodes.clear()
        loggedCycles.clear()
        lastReport = SceneConstraintReport.EMPTY
    }
}

/**
 * Deterministic solver for [ChildOf] components on a live [SceneObject] hierarchy.
 *
 * Writes only to the transient pose layer so authored transforms are never baked or dirtied, solves dependency chains
 * in topological order (including physical parent edges), and explicitly detects and skips cycles without drift.
 */
object SceneConstraintSolver {
    private data class BoundConstraint(
        val id: UUID,
        val constraint: ChildOf,
        val target: SceneObject,
        val influence: Float,
    )

    /** True when any active, enabled [ChildOf] exists in [scene]. */
    fun hasActiveConstraints(scene: Scene): Boolean =
        !scene.isClosed && scene.activeBindings(ChildOf::class).isNotEmpty()

    /** True when [root]'s scene has active constraints or previously applied transient constraint poses to clean up. */
    fun needsEvaluation(root: SceneObject): Boolean = !root.isRemoved && needsEvaluation(root.scene)

    /** True when [scene] has active constraints or previously applied transient constraint poses to clean up. */
    fun needsEvaluation(scene: Scene): Boolean {
        if (scene.isClosed) return false
        return hasActiveConstraints(scene) || scene.extensionOrNull<SceneConstraintState>()?.hasAppliedNodes == true
    }

    /**
     * True when [node] currently has at least one active, enabled [ChildOf] with positive influence resolving to an
     * active target in the same scene.
     */
    fun hasEffectiveConstraint(node: SceneObject): Boolean = collectResolvedConstraints(node).isNotEmpty()

    /**
     * Restores all transient poses previously written by [ChildOf] in [scene] before animation and montage passes run.
     */
    fun clearAppliedBeforeAnimation(scene: Scene) {
        if (scene.isClosed) return
        val state = scene.extensionOrNull<SceneConstraintState>() ?: return
        if (state.appliedNodes.isEmpty()) return
        for (node in state.appliedNodes) {
            if (!node.isRemoved && !node.scene.isClosed) node.clearTransientPose()
        }
        state.appliedNodes.clear()
    }

    /** Evaluates all active [ChildOf] constraints across [root]'s scene. */
    fun evaluate(
        root: SceneObject,
        poseTarget: PoseTarget? = null,
        touchedNodes: Set<SceneObject>? = null,
    ): SceneConstraintReport = if (root.isRemoved || root.scene.isClosed) SceneConstraintReport.EMPTY
    else evaluateScene(root.scene, poseTarget, touchedNodes)

    /** Evaluates all active [ChildOf] constraints across [scene] in topological dependency order. */
    fun evaluateScene(
        scene: Scene,
        poseTarget: PoseTarget? = null,
        touchedNodes: Set<SceneObject>? = null,
    ): SceneConstraintReport {
        if (scene.isClosed) return SceneConstraintReport.EMPTY
        val existingState = scene.extensionOrNull<SceneConstraintState>()
        if (!hasActiveConstraints(scene) && existingState?.hasAppliedNodes != true) {
            return SceneConstraintReport.EMPTY
        }
        val state = existingState ?: scene.extension(::SceneConstraintState)

        val orderedNodes = collectOrderedConstrainedNodes(scene)
        val activeMap = IdentityHashMap<SceneObject, List<BoundConstraint>>(orderedNodes.size)
        val activeNodes = ArrayList<SceneObject>(orderedNodes.size)
        for (node in orderedNodes) {
            val resolved = collectResolvedConstraints(node)
            if (resolved.isNotEmpty()) {
                activeMap[node] = resolved
                activeNodes += node
            }
        }

        for (previous in state.appliedNodes) {
            if (!previous.isRemoved && !previous.scene.isClosed && !isTouchedByAnimation(
                    previous,
                    poseTarget,
                    touchedNodes
                )
            ) {
                previous.clearTransientPose()
            }
        }
        state.appliedNodes.clear()

        if (activeNodes.isEmpty()) {
            state.lastReport = SceneConstraintReport.EMPTY
            return SceneConstraintReport.EMPTY
        }

        val activeSet = Collections.newSetFromMap(IdentityHashMap<SceneObject, Boolean>())
        activeSet.addAll(activeNodes)

        val adjacency = IdentityHashMap<SceneObject, LinkedHashSet<SceneObject>>(activeNodes.size)
        val selfCyclic = IdentityHashMap<SceneObject, MutableSet<UUID>>()
        for (node in activeNodes) {
            val deps = LinkedHashSet<SceneObject>()
            collectAncestorDeps(node.physicalParent, activeSet, deps)
            for (bound in activeMap.getValue(node)) {
                if (touchesNode(bound.target, node)) {
                    selfCyclic.getOrPut(node) { HashSet() } += bound.id
                } else {
                    collectAncestorDeps(bound.target, activeSet, deps)
                }
            }
            adjacency[node] = deps
        }

        val sccs = tarjanSccs(activeNodes, adjacency)
        val detectedCycles = ArrayList<ChildOfCycle>()
        var evaluatedCount = 0

        for (scc in sccs) {
            if (scc.size == 1) {
                val node = scc[0]
                val skipped = selfCyclic[node]
                if (skipped != null) detectedCycles += ChildOfCycle(scc)
                val safe = activeMap.getValue(node).filter { skipped == null || it.id !in skipped }
                if (evaluateNode(node, safe, poseTarget, touchedNodes, state)) evaluatedCount++
            } else {
                detectedCycles += ChildOfCycle(scc)
                val cycleSet = Collections.newSetFromMap(IdentityHashMap<SceneObject, Boolean>())
                cycleSet.addAll(scc)
                val remaining = ArrayList<SceneObject>(scc.size)
                val safeByMember = IdentityHashMap<SceneObject, List<BoundConstraint>>(scc.size)
                for (member in scc) {
                    val skipped = selfCyclic[member]
                    val safe = activeMap.getValue(member).filter { bound ->
                        (skipped == null || bound.id !in skipped) && !touchesAny(bound.target, cycleSet)
                    }
                    if (safe.isEmpty()) continue
                    remaining += member
                    safeByMember[member] = safe
                }

                if (remaining.isEmpty()) continue

                val subSet =
                    Collections.newSetFromMap(IdentityHashMap<SceneObject, Boolean>()).apply { addAll(remaining) }
                val subAdj = IdentityHashMap<SceneObject, LinkedHashSet<SceneObject>>(remaining.size)
                for (member in remaining) {
                    val deps = LinkedHashSet<SceneObject>()
                    collectAncestorDeps(member.physicalParent, subSet, deps)
                    subAdj[member] = deps
                }
                for (sub in tarjanSccs(remaining, subAdj)) {
                    if (sub.size != 1) continue
                    val member = sub[0]
                    if (evaluateNode(member, safeByMember.getValue(member), poseTarget, touchedNodes, state)) {
                        evaluatedCount++
                    }
                }
            }
        }

        logNewCycles(state, detectedCycles)
        val report = SceneConstraintReport(evaluatedCount = evaluatedCount, cycles = detectedCycles)
        state.lastReport = report
        return report
    }

    private fun evaluateNode(
        node: SceneObject,
        constraints: List<BoundConstraint>,
        poseTarget: PoseTarget?,
        touchedNodes: Set<SceneObject>?,
        state: SceneConstraintState,
    ): Boolean {
        if (constraints.isEmpty()) return false
        if (!isTouchedByAnimation(node, poseTarget, touchedNodes)) {
            node.clearTransientPose()
        }
        if (!applyConstraints(node, constraints)) return false
        state.appliedNodes += node
        return true
    }

    private fun collectOrderedConstrainedNodes(scene: Scene): List<SceneObject> {
        val bindings = scene.activeBindings(ChildOf::class)
        if (bindings.isEmpty()) return emptyList()
        val activeOwners = Collections.newSetFromMap(IdentityHashMap<SceneObject, Boolean>())
        for (binding in bindings) {
            val owner = binding.owner as? SceneObject ?: continue
            if (!owner.isRemoved && owner.isActive) activeOwners += owner
        }
        if (activeOwners.isEmpty()) return emptyList()
        val ordered = ArrayList<SceneObject>(activeOwners.size)
        fun walk(node: SceneObject) {
            if (node.isRemoved || !node.isActive) return
            if (node in activeOwners) ordered += node
            for (child in node.physicalChildren) walk(child)
        }
        for (root in scene.children) walk(root)
        return ordered
    }

    private fun collectResolvedConstraints(node: SceneObject): List<BoundConstraint> {
        if (node.isRemoved || !node.isActive) return emptyList()
        var result: ArrayList<BoundConstraint>? = null
        for ((id, component) in node.components) {
            if (component !is ChildOf || !node.componentEnabled(id)) continue
            val influence = component.effectiveInfluence()
            if (influence <= 0f) continue
            val address = component.target ?: continue
            val target = node.resolveAddress(address) ?: continue
            if (target.isRemoved || !target.isActive || target.scene !== node.scene) continue
            val list = result ?: ArrayList<BoundConstraint>(1).also { result = it }
            list += BoundConstraint(id, component, target, influence)
        }
        return result ?: emptyList()
    }

    private fun collectAncestorDeps(
        start: SceneObject?,
        activeSet: Set<SceneObject>,
        out: MutableSet<SceneObject>,
    ) {
        var cursor = start
        while (cursor != null) {
            if (cursor in activeSet) out += cursor
            cursor = cursor.physicalParent
        }
    }

    private fun touchesNode(start: SceneObject?, target: SceneObject): Boolean {
        var cursor = start
        while (cursor != null) {
            if (cursor === target) return true
            cursor = cursor.physicalParent
        }
        return false
    }

    private fun touchesAny(start: SceneObject?, targets: Set<SceneObject>): Boolean {
        var cursor = start
        while (cursor != null) {
            if (cursor in targets) return true
            cursor = cursor.physicalParent
        }
        return false
    }

    private fun tarjanSccs(
        nodes: List<SceneObject>,
        adjacency: Map<SceneObject, Set<SceneObject>>,
    ): List<List<SceneObject>> {
        var nextIndex = 0
        val indexByNode = IdentityHashMap<SceneObject, Int>(nodes.size)
        val lowLinkByNode = IdentityHashMap<SceneObject, Int>(nodes.size)
        val onStack = Collections.newSetFromMap(IdentityHashMap<SceneObject, Boolean>())
        val stack = ArrayDeque<SceneObject>()
        val result = ArrayList<List<SceneObject>>(nodes.size)

        fun strongConnect(v: SceneObject) {
            val vIndex = nextIndex++
            indexByNode[v] = vIndex
            lowLinkByNode[v] = vIndex
            stack.addLast(v)
            onStack += v

            for (w in adjacency[v].orEmpty()) {
                val wIndex = indexByNode[w]
                if (wIndex == null) {
                    strongConnect(w)
                    val lowW = lowLinkByNode.getValue(w)
                    if (lowW < lowLinkByNode.getValue(v)) lowLinkByNode[v] = lowW
                } else if (w in onStack && wIndex < lowLinkByNode.getValue(v)) {
                    lowLinkByNode[v] = wIndex
                }
            }

            if (lowLinkByNode.getValue(v) == vIndex) {
                val component = ArrayList<SceneObject>()
                while (true) {
                    val w = stack.removeLast()
                    onStack.remove(w)
                    component += w
                    if (w === v) break
                }
                result += component
            }
        }

        for (node in nodes) {
            if (node !in indexByNode) strongConnect(node)
        }
        return result
    }

    private fun isTouchedByAnimation(
        node: SceneObject,
        poseTarget: PoseTarget?,
        touchedNodes: Set<SceneObject>?,
    ): Boolean =
        (poseTarget != null && poseTarget.nodeIndex(node) != null) || (touchedNodes != null && node in touchedNodes)

    private fun applyConstraints(node: SceneObject, constraints: List<BoundConstraint>): Boolean {
        val parentWorld = node.physicalParent?.worldTransform ?: node.scene.transformParent?.matrix
        val invParent = if (parentWorld != null) {
            val inverse = MutableMat4f()
            if (!parentWorld.invert(inverse)) return false
            inverse
        } else {
            null
        }

        val current = TrsTransformF().set(node.localTransform)
        val offsetMatrix = MutableMat4f()
        val desiredWorld = MutableMat4f()
        val desiredLocal = MutableMat4f()
        val targetT = MutableVec3f()
        val targetR = MutableQuatF()
        val targetS = MutableVec3f()
        var appliedAny = false

        for (bound in constraints) {
            val targetWorld = bound.target.worldTransform
            bound.constraint.localOffsetMatrix(offsetMatrix)
            desiredWorld.set(targetWorld).mul(offsetMatrix)
            if (invParent != null) desiredLocal.set(invParent).mul(desiredWorld) else desiredLocal.set(desiredWorld)
            desiredLocal.decompose(targetT, targetR, targetS)

            val w = bound.influence
            if (w >= 1f) {
                current.setCompositionOf(targetT, targetR, targetS)
            } else {
                current.translation.mix(targetT, w)
                current.rotation.mix(targetR, w, current.rotation)
                current.scale.mix(targetS, w)
                current.markDirty()
            }
            appliedAny = true
        }

        if (appliedAny) node.setTransientPose(current)
        return appliedAny
    }

    private fun logNewCycles(state: SceneConstraintState, cycles: List<ChildOfCycle>) {
        for (cycle in cycles) {
            val description = cycle.describe()
            if (state.loggedCycles.add(description)) {
                HollowEngine.LOGGER.warn("Skipping cyclic ChildOf dependency: {}", description)
            }
        }
    }
}
