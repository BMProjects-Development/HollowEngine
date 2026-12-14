package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseContributor
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePriorities
import ru.hollowhorizon.hollowengine.client.models.internal.animator.poseContributor
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngineOrNull
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableQuatF
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import kotlin.collections.ArrayDeque

/** One explicit cycle detected among [ChildOf] and hierarchy dependencies. */
data class ChildOfCycle(val nodes: List<SceneObject>) {
    fun describe(): String = nodes.joinToString(" -> ") { node ->
        if (node.isRemoved) node.name else node.address.path.joinToString("/").ifEmpty { node.name }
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

/** Only nodes currently driven by a constraint need a return pose. */
internal class SceneConstraintState : AutoCloseable {
    val returnPoses = IdentityHashMap<SceneObject, TrsTransformF>()
    val loggedCycles: MutableSet<String> = HashSet()
    var lastReport: SceneConstraintReport = SceneConstraintReport.EMPTY

    override fun close() {
        returnPoses.clear()
        loggedCycles.clear()
        lastReport = SceneConstraintReport.EMPTY
    }
}

/**
 * Deterministic solver for [ChildOf] components on a live [SceneObject] hierarchy.
 *
 * Solves dependency chains in topological order (including physical parent edges), detects and skips cycles explicitly,
 * and writes resolved local transforms directly into [SceneObject.localTransform] without triggering scene saving.
 */
object SceneConstraintSolver {
    private data class BoundConstraint(
        val id: UUID,
        val constraint: ChildOf,
        val address: SceneAddress,
        val target: SceneObject,
    )

    internal fun unconstrainedPose(node: SceneObject) =
        node.scene.extensionOrNull<SceneConstraintState>()?.returnPoses?.get(node) ?: node.localTransform

    /** A pose track may start or end while ChildOf still controls the same node. */
    internal fun setUnconstrainedPose(node: SceneObject, pose: TrsTransformF) {
        node.scene.extensionOrNull<SceneConstraintState>()?.returnPoses?.get(node)?.set(pose)
        node.localTransform.set(pose)
    }

    internal fun restore(node: SceneObject) {
        node.scene.extensionOrNull<SceneConstraintState>()?.returnPoses?.remove(node)?.let(node.localTransform::set)
    }

    /** True when any active, enabled [ChildOf] exists in [scene]. */
    fun hasActiveConstraints(scene: Scene): Boolean =
        !scene.isClosed && scene.activeBindings(ChildOf::class).isNotEmpty()

    /** True when [root]'s scene has any active, enabled [ChildOf]. */
    fun hasActiveConstraints(root: SceneObject): Boolean = !root.isRemoved && hasActiveConstraints(root.scene)

    /** True when [node] has at least one active, enabled [ChildOf] resolving to an active target. */
    fun hasEffectiveConstraint(node: SceneObject): Boolean = collectResolvedConstraints(node).isNotEmpty()

    /**
     * Re-evaluates remaining [ChildOf] constraints on [node], or restores [node]'s local transform back to its
     * pre-constraint pose when no effective [ChildOf] remains, and notifies mounted models so cached static
     * submissions refresh immediately.
     */
    internal fun onConstraintMutated(node: SceneObject) {
        if (node.isRemoved || node.scene.isClosed) return
        if (hasEffectiveConstraint(node)) {
            evaluateScene(node.scene)
        } else {
            restore(node)
        }
        node.scene.poseEngineOrNull?.notifyMountedModels()
    }

    /** Creates a [PoseContributor] that evaluates scene [ChildOf] constraints at [PosePriorities.CONSTRAINT]. */
    fun asContributor(sceneProvider: () -> Scene?): PoseContributor = poseContributor(
        priority = PosePriorities.CONSTRAINT,
        isActive = { sceneProvider()?.let(::hasActiveConstraints) == true },
        keepsPoseLive = { sceneProvider()?.let(::hasActiveConstraints) == true },
    ) { _, _ ->
        sceneProvider()?.let(::evaluateScene)
    }

    /** Evaluates all active [ChildOf] constraints across [root]'s scene. */
    fun evaluate(root: SceneObject): SceneConstraintReport =
        if (root.isRemoved || root.scene.isClosed) SceneConstraintReport.EMPTY else evaluateScene(root.scene)

    /** Evaluates all active [ChildOf] constraints across [scene] in topological dependency order. */
    fun evaluateScene(scene: Scene): SceneConstraintReport = evaluateScenes(listOf(scene))

    /**
     * Evaluates all active [ChildOf] constraints across one or more linked [scenes] in a single unified
     * topological dependency graph (supporting cross-scene edges and detecting cross-scene cycles via Tarjan SCC).
     */
    fun evaluateScenes(scenes: Collection<Scene>): SceneConstraintReport {
        val liveScenes = scenes.filter { !it.isClosed && hasActiveConstraints(it) }.distinct()
        if (liveScenes.isEmpty()) return SceneConstraintReport.EMPTY

        val orderedNodes = ArrayList<SceneObject>()
        for (scene in liveScenes) {
            orderedNodes += collectOrderedConstrainedNodes(scene)
        }
        val activeMap = IdentityHashMap<SceneObject, List<BoundConstraint>>(orderedNodes.size)
        val activeNodes = ArrayList<SceneObject>(orderedNodes.size)
        for (node in orderedNodes) {
            val resolved = collectResolvedConstraints(node)
            if (resolved.isNotEmpty()) {
                activeMap[node] = resolved
                activeNodes += node
            } else restore(node)
        }

        if (activeNodes.isEmpty()) {
            for (scene in liveScenes) scene.extension(::SceneConstraintState).lastReport = SceneConstraintReport.EMPTY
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
                val safe = activeMap.getValue(node).lastOrNull { skipped == null || it.id !in skipped }
                if (safe != null && applyConstraint(node, safe)) evaluatedCount++ else restore(node)
            } else {
                detectedCycles += ChildOfCycle(scc)
                val cycleSet = Collections.newSetFromMap(IdentityHashMap<SceneObject, Boolean>())
                cycleSet.addAll(scc)
                val remaining = ArrayList<SceneObject>(scc.size)
                val safeByMember = IdentityHashMap<SceneObject, BoundConstraint>(scc.size)
                for (member in scc) {
                    val skipped = selfCyclic[member]
                    val safe = activeMap.getValue(member).lastOrNull { bound ->
                        (skipped == null || bound.id !in skipped) && !touchesAny(bound.target, cycleSet)
                    } ?: continue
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
                    if (applyConstraint(member, safeByMember.getValue(member))) evaluatedCount++
                }
            }
        }

        val report = SceneConstraintReport(evaluatedCount = evaluatedCount, cycles = detectedCycles)
        for (scene in liveScenes) {
            val state = scene.extension(::SceneConstraintState)
            logNewCycles(state, detectedCycles)
            state.lastReport = report
        }
        return report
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
            val address = component.targetAddress ?: continue
            val target = component.target ?: continue
            if (target.isRemoved || target.scene.isClosed || !target.isActive) continue
            val list = result ?: ArrayList<BoundConstraint>(1).also { result = it }
            list += BoundConstraint(id, component, address, target)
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

    private fun applyConstraint(node: SceneObject, bound: BoundConstraint): Boolean {
        val parentWorld = node.physicalParent?.worldTransform ?: node.scene.transformParent?.matrix
        val targetWorld = node.resolveAddressInOwnSpace(bound.address)?.second ?: return false
        val desiredWorld = MutableMat4f().set(targetWorld).mul(bound.constraint.localOffsetMatrix())
        val desiredLocal = if (parentWorld != null) {
            val invParent = MutableMat4f()
            if (!parentWorld.invert(invParent)) return false
            invParent.mul(desiredWorld)
        } else {
            desiredWorld
        }

        val targetT = MutableVec3f()
        val targetR = MutableQuatF()
        val targetS = MutableVec3f()
        desiredLocal.decompose(targetT, targetR, targetS)
        node.scene.extension(::SceneConstraintState).returnPoses.getOrPut(node) { TrsTransformF().set(node.localTransform) }
        node.localTransform.setCompositionOf(targetT, targetR, targetS)
        return true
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
