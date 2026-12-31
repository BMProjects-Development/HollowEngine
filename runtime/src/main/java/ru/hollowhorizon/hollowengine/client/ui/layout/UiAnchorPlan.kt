package ru.hollowhorizon.hollowengine.client.ui.layout

import ru.hollowhorizon.hollowengine.client.ui.UiNode
import ru.hollowhorizon.hollowengine.client.ui.UiProfileFrame
import ru.hollowhorizon.hollowengine.client.ui.inputId
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
import ru.hollowhorizon.hollowengine.common.utils.stronglyConnectedComponents
import java.util.IdentityHashMap

/** Only anchored nodes and their descendants defer transforms until all rectangles are measured. */
internal class UiAnchorPlan(nodes: List<UiNode>) {
    private class Step(val node: UiNode, val parent: UiNode, val target: UiNode?, val cycle: Boolean)
    private val steps = ArrayList<Step>()
    private val affected = IdentityHashMap<UiNode, Int>()
    private val branches = hashSetOf<UiNode>()
    val ancestors: Set<UiNode> get() = branches

    fun affects(node: UiNode) = node in affected

    var invalid = false
        private set

    fun invalidate() { invalid = true }

    init {
        val byId = HashMap<String, UiNode>()
        val parents = IdentityHashMap<UiNode, UiNode>()
        val ordered = ArrayList<UiNode>()
        for (node in nodes) {
            node.inputId?.let { byId[it] = node }
            for (child in node.children) parents[child] = node
            val parent = parents[node] ?: continue
            if (parent in affected || node.resolvedSnapshot[UiProps.Anchor] != null) {
                affected[node] = ordered.size
                ordered.add(node)
            }
        }
        val targets = IdentityHashMap<UiNode, UiNode>()
        val edges = IdentityHashMap<UiNode, Set<UiNode>>()
        for (node in ordered) {
            val parent = parents.getValue(node)
            val anchor = node.resolvedSnapshot[UiProps.Anchor]
            if (anchor != null) {
                var cursor: UiNode? = parent
                while (cursor != null && branches.add(cursor)) cursor = parents[cursor]
            }
            val target = anchor?.dependencyId?.let(byId::get)
            if (target != null) targets[node] = target
            edges[node] = buildSet {
                if (parent in affected) add(parent)
                if (target != null && target in affected) add(target)
            }
        }
        for (group in stronglyConnectedComponents(ordered, edges)) {
            val members = if (group.size > 1) group.toHashSet() else emptySet()
            for (node in group.sortedBy { affected.getValue(it) }) {
                val target = targets[node]
                steps.add(Step(node, parents.getValue(node), target, target === node || target in members))
            }
        }
    }

    /** Rebuild from untransformed rectangles even if the previous frame supplied a retained subtree. */
    fun place(layouts: MutableMap<UiNode, UiLayoutNode>, previous: UiLayoutResult?, profile: UiProfileFrame?) {
        val retained = previous?.takeIf { it.anchorAncestors === ancestors }?.nodes
        for (step in steps) {
            val node = step.node
            val layout = layouts[node] ?: continue
            val parent = layouts[step.parent] ?: continue
            val style = node.resolvedSnapshot
            val target = step.target?.let(layouts::get)
            if (retained != null && retained[node] === layout && retained[step.parent] === parent &&
                (step.target == null || retained[step.target] === target)) continue
            if (profile != null) profile.matrixCalculations++
            val anchor = style[UiProps.Anchor]?.resolve(layout, parent, target, step.cycle)
            val transform = style.placedTransform(layout.rect, parent.rect, parent.worldTransform, anchor)
            val input = transform.plane()
            val clip = style.placedClip(layout.rect, layout.overflowClip, parent.clip, input)
            val inside = parent.insideFramebuffer || parent.needsFramebuffer
            val needsLayer = style.needsLayer(node, transform, inside)
            if (needsLayer && profile != null) profile.framebufferNodes++
            layouts[node] = layout.copy(
                worldTransform = transform,
                inputTransform = input,
                outerClip = parent.clip,
                clip = clip,
                insideFramebuffer = inside,
                needsFramebuffer = needsLayer,
                anchor = anchor,
            )
        }
    }
}
