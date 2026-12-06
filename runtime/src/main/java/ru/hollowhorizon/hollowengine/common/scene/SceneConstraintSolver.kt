package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableQuatF
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import kotlin.math.abs
import kotlin.math.sqrt

/** One explicit cycle detected among [ChildOf] and hierarchy dependencies. */
data class ChildOfCycle(val nodes: List<SceneObject>) {
    fun describe(): String = nodes.joinToString(" -> ") { node ->
        if (node.isRemoved) node.name else "${node.name}(${node.address.instanceId.toString().take(8)})"
    }
}

/** Diagnostic summary returned from evaluating [ChildOf]s on a scene or subtree. */
data class SceneConstraintReport(
    val evaluatedCount: Int = 0,
    val cycles: List<ChildOfCycle> = emptyList(),
) {
    val hasCycles: Boolean get() = cycles.isNotEmpty()

    companion object {
        val EMPTY = SceneConstraintReport()
    }
}

/** Per-scene runtime tracking for [ChildOf] evaluation, cleanup, and cycle log deduplication. */
internal class SceneConstraintState : AutoCloseable {
    val appliedNodes: MutableSet<SceneObject> = Collections.newSetFromMap(IdentityHashMap())
    val evaluatedInFrame: MutableSet<SceneObject> = Collections.newSetFromMap(IdentityHashMap())
    val loggedCycles: MutableSet<String> = HashSet()
    var lastFrameToken: Long = Long.MIN_VALUE
    var lastReport: SceneConstraintReport = SceneConstraintReport.EMPTY

    val hasAppliedNodes: Boolean get() = appliedNodes.isNotEmpty()

    fun beginFrame(frameToken: Long) {
        if (frameToken == Long.MIN_VALUE) return
        if (lastFrameToken != frameToken) {
            lastFrameToken = frameToken
            evaluatedInFrame.clear()
        }
    }

    override fun close() {
        appliedNodes.clear()
        evaluatedInFrame.clear()
        loggedCycles.clear()
        lastFrameToken = Long.MIN_VALUE
        lastReport = SceneConstraintReport.EMPTY
    }
}

/**
 * Deterministic solver for [ChildOf] components on a live [SceneObject] hierarchy.
 *
 * Writes only to the transient runtime pose layer ([SceneObject.setTransientPose] / [SceneObject.clearTransientPose])
 * so authored transforms are never baked or dirtied, solves dependency chains in topological order (including
 * physical parent hierarchy edges), and explicitly detects and skips cycles without infinite recursion or drift.
 */
object SceneConstraintSolver {
    private const val MIN_ORTHO_LENGTH = 1.0e-6f
    private const val MIN_QUAT_LENGTH_SQ = 1.0e-12f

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
    fun needsEvaluation(root: SceneObject): Boolean {
        if (root.isRemoved || root.scene.isClosed) return false
        return needsEvaluation(root.scene)
    }

    /** True when [scene] has active constraints or previously applied transient constraint poses to clean up. */
    fun needsEvaluation(scene: Scene): Boolean {
        if (scene.isClosed) return false
        if (hasActiveConstraints(scene)) return true
        return scene.extensionOrNull<SceneConstraintState>()?.hasAppliedNodes == true
    }

    /**
     * True when [node] currently has at least one active, enabled [ChildOf] with positive influence
     * resolving to an active target in the same scene.
     */
    fun hasEffectiveConstraint(node: SceneObject): Boolean = collectResolvedConstraints(node).isNotEmpty()

    /**
     * Restores all transient poses previously written by [ChildOf] in [scene] before Phase-1 animation
     * and montage overrides run. This guarantees that nodes disabled during `PoseTarget.resetPose()` and then
     * re-enabled by a montage/override track cannot retain stale prior-frame constraint outputs.
     */
    fun clearAppliedBeforeAnimation(scene: Scene) {
        if (scene.isClosed) return
        val state = scene.extensionOrNull<SceneConstraintState>() ?: return
        if (state.appliedNodes.isEmpty()) return
        for (node in state.appliedNodes) {
            if (!node.isRemoved && !node.scene.isClosed) {
                node.clearTransientPose()
            }
        }
        state.appliedNodes.clear()
    }

    fun lastReport(scene: Scene): SceneConstraintReport =
        scene.extensionOrNull<SceneConstraintState>()?.lastReport ?: SceneConstraintReport.EMPTY

    /**
     * Evaluates [ChildOf]s inside [root]'s subtree (pulling in any upstream constrained dependencies from
     * [root]'s scene in topological order).
     */
    fun evaluate(
        root: SceneObject,
        poseTarget: PoseTarget? = null,
        frameToken: Long = Long.MIN_VALUE,
        touchedNodes: Set<SceneObject>? = null,
    ): SceneConstraintReport {
        if (root.isRemoved || root.scene.isClosed) return SceneConstraintReport.EMPTY
        return evaluateInternal(
            scene = root.scene,
            scopeRoot = root,
            poseTarget = poseTarget,
            touchedNodes = touchedNodes,
            frameToken = frameToken,
            skipAlreadyEvaluated = false,
        )
    }

    /** Evaluates all active [ChildOf]s across [scene]. */
    fun evaluateScene(
        scene: Scene,
        poseTarget: PoseTarget? = null,
        frameToken: Long = Long.MIN_VALUE,
        touchedNodes: Set<SceneObject>? = null,
    ): SceneConstraintReport {
        if (scene.isClosed) return SceneConstraintReport.EMPTY
        return evaluateInternal(
            scene = scene,
            scopeRoot = null,
            poseTarget = poseTarget,
            touchedNodes = touchedNodes,
            frameToken = frameToken,
            skipAlreadyEvaluated = false,
        )
    }

    /**
     * Evaluates any constrained nodes under [root] not already evaluated during [frameToken] (for example plain
     * sibling nodes outside a mounted model's [PoseTarget] or scenes with no animator).
     */
    fun evaluateRemaining(
        root: SceneObject,
        frameToken: Long,
        touchedNodes: Set<SceneObject>? = null,
    ): SceneConstraintReport {
        if (root.isRemoved || root.scene.isClosed) return SceneConstraintReport.EMPTY
        return evaluateInternal(
            scene = root.scene,
            scopeRoot = root,
            poseTarget = null,
            touchedNodes = touchedNodes,
            frameToken = frameToken,
            skipAlreadyEvaluated = true,
        )
    }

    private fun evaluateInternal(
        scene: Scene,
        scopeRoot: SceneObject?,
        poseTarget: PoseTarget?,
        touchedNodes: Set<SceneObject>?,
        frameToken: Long,
        skipAlreadyEvaluated: Boolean,
    ): SceneConstraintReport {
        val state = scene.extensionOrNull<SceneConstraintState>()
        if (!hasActiveConstraints(scene) && state?.hasAppliedNodes != true) {
            return SceneConstraintReport.EMPTY
        }
        val activeState = state ?: scene.extension(::SceneConstraintState)
        activeState.beginFrame(frameToken)

        val orderedSceneNodes = collectOrderedConstrainedNodes(scene)
        val activeMap = IdentityHashMap<SceneObject, List<BoundConstraint>>(orderedSceneNodes.size)
        for (node in orderedSceneNodes) {
            val resolved = collectResolvedConstraints(node)
            if (resolved.isNotEmpty()) activeMap[node] = resolved
        }

        val candidates = selectCandidates(
            orderedNodes = orderedSceneNodes,
            activeMap = activeMap,
            scopeRoot = scopeRoot,
            alreadyEvaluated = if (skipAlreadyEvaluated) activeState.evaluatedInFrame else null,
        )

        val candidateSet = Collections.newSetFromMap(IdentityHashMap<SceneObject, Boolean>())
        candidateSet.addAll(candidates)

        val previousIterator = activeState.appliedNodes.iterator()
        while (previousIterator.hasNext()) {
            val previous = previousIterator.next()
            if (previous.isRemoved || previous.scene.isClosed) {
                previousIterator.remove()
                continue
            }
            if (skipAlreadyEvaluated && previous in activeState.evaluatedInFrame) continue
            val shouldRestore =
                previous in candidateSet || previous !in activeMap || scopeRoot == null || previous.isInBranch(scopeRoot)
            if (shouldRestore) {
                if (!isTouchedByAnimation(previous, poseTarget, touchedNodes)) {
                    previous.clearTransientPose()
                }
                previousIterator.remove()
            }
        }

        val adjacency = IdentityHashMap<SceneObject, LinkedHashSet<SceneObject>>(candidates.size)
        val selfCyclicConstraints = IdentityHashMap<SceneObject, MutableSet<UUID>>()

        for (node in candidates) {
            val deps = LinkedHashSet<SceneObject>()
            // Hierarchy dependency: physical ancestors must be posed before this node computes parentWorld^-1.
            var ancestor = node.physicalParent
            while (ancestor != null) {
                if (ancestor in candidateSet) deps += ancestor
                ancestor = ancestor.physicalParent
            }
            // Constraint target dependencies (walking target and all of target's physical ancestors).
            for (bound in activeMap[node].orEmpty()) {
                var hitsSelf = false
                var targetCursor: SceneObject? = bound.target
                while (targetCursor != null) {
                    if (targetCursor === node) {
                        hitsSelf = true
                        break
                    }
                    targetCursor = targetCursor.physicalParent
                }
                if (hitsSelf) {
                    selfCyclicConstraints.getOrPut(node) { HashSet() } += bound.id
                    continue
                }
                targetCursor = bound.target
                while (targetCursor != null) {
                    if (targetCursor in candidateSet) deps += targetCursor
                    targetCursor = targetCursor.physicalParent
                }
            }
            adjacency[node] = deps
        }

        val sccs = tarjanSccs(candidates, adjacency)
        val multiCycleSccs = IdentityHashMap<SceneObject, Set<SceneObject>>()
        val detectedCycles = ArrayList<ChildOfCycle>()

        for (scc in sccs) {
            if (scc.size > 1) {
                val sccMembers = Collections.newSetFromMap(IdentityHashMap<SceneObject, Boolean>())
                sccMembers.addAll(scc)
                for (member in scc) multiCycleSccs[member] = sccMembers
                detectedCycles += ChildOfCycle(scc)
            }
        }
        for (node in candidates) {
            if (node in selfCyclicConstraints && node !in multiCycleSccs) {
                detectedCycles += ChildOfCycle(listOf(node))
            }
        }

        logNewCycles(activeState, detectedCycles)

        val retainedMap = IdentityHashMap<SceneObject, List<BoundConstraint>>(candidates.size)
        for (node in candidates) {
            val skipped = selfCyclicConstraints[node]
            val cycleSet = multiCycleSccs[node]
            val safeConstraints = activeMap[node].orEmpty().filter { bound ->
                (skipped == null || bound.id !in skipped) && (cycleSet == null || !touchesAny(bound.target, cycleSet))
            }
            if (safeConstraints.isNotEmpty()) {
                retainedMap[node] = safeConstraints
            }
            if (frameToken != Long.MIN_VALUE) activeState.evaluatedInFrame += node
        }

        val retainedNodes = candidates.filter { it in retainedMap }
        val retainedSet = Collections.newSetFromMap(IdentityHashMap<SceneObject, Boolean>())
        retainedSet.addAll(retainedNodes)
        val retainedAdjacency = IdentityHashMap<SceneObject, LinkedHashSet<SceneObject>>(retainedNodes.size)
        for (node in retainedNodes) {
            val deps = LinkedHashSet<SceneObject>()
            var ancestor = node.physicalParent
            while (ancestor != null) {
                if (ancestor in retainedSet) deps += ancestor
                ancestor = ancestor.physicalParent
            }
            for (bound in retainedMap[node].orEmpty()) {
                var targetCursor: SceneObject? = bound.target
                while (targetCursor != null) {
                    if (targetCursor in retainedSet) deps += targetCursor
                    targetCursor = targetCursor.physicalParent
                }
            }
            retainedAdjacency[node] = deps
        }

        val retainedOrder = tarjanSccs(retainedNodes, retainedAdjacency)
        val appliedThisPass = Collections.newSetFromMap(IdentityHashMap<SceneObject, Boolean>())
        var evaluatedCount = 0

        for (component in retainedOrder) {
            if (component.size != 1) continue
            val node = component.single()
            val safeConstraints = retainedMap[node].orEmpty()
            resetIfUntouched(node, poseTarget, touchedNodes)
            if (applyConstraints(node, safeConstraints)) {
                appliedThisPass += node
                evaluatedCount++
            }
        }

        activeState.appliedNodes.addAll(appliedThisPass)

        val report = SceneConstraintReport(evaluatedCount = evaluatedCount, cycles = detectedCycles)
        activeState.lastReport = report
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

    private fun selectCandidates(
        orderedNodes: List<SceneObject>,
        activeMap: Map<SceneObject, List<BoundConstraint>>,
        scopeRoot: SceneObject?,
        alreadyEvaluated: Set<SceneObject>?,
    ): List<SceneObject> {
        if (activeMap.isEmpty()) return emptyList()
        val required = Collections.newSetFromMap(IdentityHashMap<SceneObject, Boolean>())
        val queue = ArrayDeque<SceneObject>()

        fun enqueue(node: SceneObject) {
            if (node !in activeMap) return
            if (alreadyEvaluated != null && node in alreadyEvaluated) return
            if (required.add(node)) queue.addLast(node)
        }

        for (node in orderedNodes) {
            if (node !in activeMap) continue
            if (scopeRoot == null || node.isInBranch(scopeRoot)) enqueue(node)
        }

        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            var ancestor = current.physicalParent
            while (ancestor != null) {
                enqueue(ancestor)
                ancestor = ancestor.physicalParent
            }
            for (bound in activeMap[current].orEmpty()) {
                var targetCursor: SceneObject? = bound.target
                while (targetCursor != null) {
                    enqueue(targetCursor)
                    targetCursor = targetCursor.physicalParent
                }
            }
        }

        return orderedNodes.filter { it in required }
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
        val result = ArrayList<List<SceneObject>>()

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
                    val lowV = lowLinkByNode.getValue(v)
                    val lowW = lowLinkByNode.getValue(w)
                    if (lowW < lowV) lowLinkByNode[v] = lowW
                } else if (w in onStack) {
                    val lowV = lowLinkByNode.getValue(v)
                    if (wIndex < lowV) lowLinkByNode[v] = wIndex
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

    private fun touchesAny(node: SceneObject, targets: Set<SceneObject>): Boolean {
        var cursor: SceneObject? = node
        while (cursor != null) {
            if (cursor in targets) return true
            cursor = cursor.physicalParent
        }
        return false
    }

    private fun isTouchedByAnimation(
        node: SceneObject,
        poseTarget: PoseTarget?,
        touchedNodes: Set<SceneObject>?,
    ): Boolean =
        (poseTarget != null && poseTarget.nodeIndex(node) != null) || (touchedNodes != null && node in touchedNodes)

    private fun resetIfUntouched(
        node: SceneObject,
        poseTarget: PoseTarget?,
        touchedNodes: Set<SceneObject>?,
    ) {
        if (!isTouchedByAnimation(node, poseTarget, touchedNodes)) {
            node.clearTransientPose()
        }
    }

    private fun applyConstraints(node: SceneObject, constraints: List<BoundConstraint>): Boolean {
        val parentWorld = node.physicalParent?.worldTransform ?: node.scene.transformParent?.matrix
        val invParent = if (parentWorld != null) {
            val inverse = MutableMat4f()
            if (!parentWorld.invert(inverse) || !isFiniteMatrix(inverse)) return false
            inverse
        } else {
            null
        }

        val current = TrsTransformF().set(node.localTransform)
        val offsetMatrix = MutableMat4f()
        val desiredWorld = MutableMat4f()
        val desiredLocal = MutableMat4f()
        var appliedAny = false

        for (bound in constraints) {
            val targetWorld = bound.target.worldTransform
            if (!isFiniteMatrix(targetWorld)) continue
            bound.constraint.localOffsetMatrix(offsetMatrix)
            desiredWorld.set(targetWorld).mul(offsetMatrix)
            if (invParent != null) {
                desiredLocal.set(invParent).mul(desiredWorld)
            } else {
                desiredLocal.set(desiredWorld)
            }
            val decomposed =
                decomposeSafely(desiredLocal, fallbackRotation = canonicalUnitQuat(current.rotation)) ?: continue

            blendTrs(current, decomposed, bound.influence)
            appliedAny = true
        }

        if (appliedAny) {
            node.setTransientPose(current)
        }
        return appliedAny
    }

    /**
     * Decomposes [matrix] into finite, deterministic TRS components.
     */
    internal fun decomposeSafely(matrix: Mat4f, fallbackRotation: QuatF = QuatF.IDENTITY): TrsTransformF? {
        if (!isFiniteMatrix(matrix)) return null
        val tx = matrix.m03
        val ty = matrix.m13
        val tz = matrix.m23

        val c0x = matrix.m00
        val c0y = matrix.m10
        val c0z = matrix.m20
        val c1x = matrix.m01
        val c1y = matrix.m11
        val c1z = matrix.m21
        val c2x = matrix.m02
        val c2y = matrix.m12
        val c2z = matrix.m22

        val rawSx = sqrt(c0x * c0x + c0y * c0y + c0z * c0z)
        val rawSy = sqrt(c1x * c1x + c1y * c1y + c1z * c1z)
        val rawSz = sqrt(c2x * c2x + c2y * c2y + c2z * c2z)

        if (!rawSx.isFinite() || !rawSy.isFinite() || !rawSz.isFinite()) return null

        val det3 = c0x * (c1y * c2z - c1z * c2y) - c0y * (c1x * c2z - c1z * c2x) + c0z * (c1x * c2y - c1y * c2x)
        val signX = if (det3 < 0f) -1f else 1f

        if (rawSx < MIN_ORTHO_LENGTH || rawSy < MIN_ORTHO_LENGTH || rawSz < MIN_ORTHO_LENGTH) {
            return TrsTransformF().setCompositionOf(
                Vec3f(tx, ty, tz),
                canonicalUnitQuat(fallbackRotation),
                Vec3f(rawSx * signX, rawSy, rawSz),
            )
        }

        val invX = signX / rawSx
        val u0x = c0x * invX
        val u0y = c0y * invX
        val u0z = c0z * invX

        val dot01 = c1x * u0x + c1y * u0y + c1z * u0z
        val o1x = c1x - dot01 * u0x
        val o1y = c1y - dot01 * u0y
        val o1z = c1z - dot01 * u0z
        val o1Len = sqrt(o1x * o1x + o1y * o1y + o1z * o1z)
        if (!o1Len.isFinite() || o1Len < MIN_ORTHO_LENGTH) {
            return TrsTransformF().setCompositionOf(
                Vec3f(tx, ty, tz),
                canonicalUnitQuat(fallbackRotation),
                Vec3f(rawSx * signX, rawSy, rawSz),
            )
        }
        val u1x = o1x / o1Len
        val u1y = o1y / o1Len
        val u1z = o1z / o1Len

        val u2x = u0y * u1z - u0z * u1y
        val u2y = u0z * u1x - u0x * u1z
        val u2z = u0x * u1y - u0y * u1x
        val u2Len = sqrt(u2x * u2x + u2y * u2y + u2z * u2z)
        if (!u2Len.isFinite() || u2Len < MIN_ORTHO_LENGTH) {
            return TrsTransformF().setCompositionOf(
                Vec3f(tx, ty, tz),
                canonicalUnitQuat(fallbackRotation),
                Vec3f(rawSx * signX, rawSy, rawSz),
            )
        }
        val r02 = u2x / u2Len
        val r12 = u2y / u2Len
        val r22 = u2z / u2Len

        val sx = c0x * u0x + c0y * u0y + c0z * u0z
        val sy = c1x * u1x + c1y * u1y + c1z * u1z
        val sz = c2x * r02 + c2y * r12 + c2z * r22
        if (!sx.isFinite() || !sy.isFinite() || !sz.isFinite()) return null

        val rotation = quatFromOrthonormalBasis(
            r00 = u0x, r01 = u1x, r02 = r02,
            r10 = u0y, r11 = u1y, r12 = r12,
            r20 = u0z, r21 = u1z, r22 = r22,
        ) ?: canonicalUnitQuat(fallbackRotation)

        return TrsTransformF().setCompositionOf(
            Vec3f(tx, ty, tz),
            rotation,
            Vec3f(sx, sy, sz),
        )
    }

    private fun quatFromOrthonormalBasis(
        r00: Float, r01: Float, r02: Float,
        r10: Float, r11: Float, r12: Float,
        r20: Float, r21: Float, r22: Float,
    ): QuatF? {
        val trace = r00 + r11 + r22
        val qx: Float
        val qy: Float
        val qz: Float
        val qw: Float
        when {
            trace > 0f -> {
                val s = sqrt((trace + 1f).coerceAtLeast(0f)) * 2f
                if (s < MIN_ORTHO_LENGTH) return null
                qw = 0.25f * s
                qx = (r21 - r12) / s
                qy = (r02 - r20) / s
                qz = (r10 - r01) / s
            }

            r00 > r11 && r00 > r22 -> {
                val s = sqrt((1f + r00 - r11 - r22).coerceAtLeast(0f)) * 2f
                if (s < MIN_ORTHO_LENGTH) return null
                qw = (r21 - r12) / s
                qx = 0.25f * s
                qy = (r01 + r10) / s
                qz = (r02 + r20) / s
            }

            r11 > r22 -> {
                val s = sqrt((1f + r11 - r00 - r22).coerceAtLeast(0f)) * 2f
                if (s < MIN_ORTHO_LENGTH) return null
                qw = (r02 - r20) / s
                qx = (r01 + r10) / s
                qy = 0.25f * s
                qz = (r12 + r21) / s
            }

            else -> {
                val s = sqrt((1f + r22 - r00 - r11).coerceAtLeast(0f)) * 2f
                if (s < MIN_ORTHO_LENGTH) return null
                qw = (r10 - r01) / s
                qx = (r02 + r20) / s
                qy = (r12 + r21) / s
                qz = 0.25f * s
            }
        }
        return canonicalUnitQuatOrNull(qx, qy, qz, qw)
    }

    private fun blendTrs(base: TrsTransformF, target: TrsTransformF, influence: Float) {
        val w = influence.coerceIn(0f, 1f)
        if (w <= 0f) return
        if (w >= 1f) {
            base.setCompositionOf(
                Vec3f(target.translation),
                canonicalUnitQuat(target.rotation),
                Vec3f(target.scale),
            )
            return
        }
        val t = MutableVec3f(base.translation).mix(target.translation, w)
        val q0 = canonicalUnitQuat(base.rotation)
        val q1 = canonicalUnitQuat(target.rotation)
        val q = canonicalUnitQuat(q0.mix(q1, w, MutableQuatF()))
        val s = MutableVec3f(base.scale).mix(target.scale, w)
        base.setCompositionOf(t, q, s)
    }

    private fun canonicalUnitQuat(q: QuatF): QuatF = canonicalUnitQuatOrNull(q.x, q.y, q.z, q.w) ?: QuatF.IDENTITY

    private fun canonicalUnitQuatOrNull(x: Float, y: Float, z: Float, w: Float): QuatF? {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite() || !w.isFinite()) return null
        val lenSq = x * x + y * y + z * z + w * w
        if (!lenSq.isFinite() || lenSq <= MIN_QUAT_LENGTH_SQ) return null
        val invLen = 1f / sqrt(lenSq)
        var nx = x * invLen
        var ny = y * invLen
        var nz = z * invLen
        var nw = w * invLen
        val flip =
            nw < -1.0e-7f || (abs(nw) <= 1.0e-7f && (nx < -1.0e-7f || (abs(nx) <= 1.0e-7f && (ny < -1.0e-7f || (abs(ny) <= 1.0e-7f && nz < 0f)))))
        if (flip) {
            nx = -nx; ny = -ny; nz = -nz; nw = -nw
        }
        return QuatF(nx, ny, nz, nw)
    }

    private fun isFiniteMatrix(m: Mat4f): Boolean =
        m.m00.isFinite() && m.m01.isFinite() && m.m02.isFinite() && m.m03.isFinite() && m.m10.isFinite() && m.m11.isFinite() && m.m12.isFinite() && m.m13.isFinite() && m.m20.isFinite() && m.m21.isFinite() && m.m22.isFinite() && m.m23.isFinite() && m.m30.isFinite() && m.m31.isFinite() && m.m32.isFinite() && m.m33.isFinite()

    private fun logNewCycles(state: SceneConstraintState, cycles: List<ChildOfCycle>) {
        if (cycles.isEmpty()) return
        for (cycle in cycles) {
            val description = cycle.describe()
            if (state.loggedCycles.add(description)) {
                HollowEngine.LOGGER.warn("Skipping cyclic ChildOfConstraint dependency: {}", description)
            }
        }
    }
}
