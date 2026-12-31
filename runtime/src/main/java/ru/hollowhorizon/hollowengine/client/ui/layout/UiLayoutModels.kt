package ru.hollowhorizon.hollowengine.client.ui.layout

import ru.hollowhorizon.hollowengine.client.ui.UiMatrix4
import ru.hollowhorizon.hollowengine.client.ui.UiNode
import ru.hollowhorizon.hollowengine.client.ui.scroll.ScrollbarNode
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollOffset
import ru.hollowhorizon.hollowengine.client.ui.style.UiComputedStyle
import ru.hollowhorizon.hollowengine.client.ui.style.layer
import ru.hollowhorizon.hollowengine.client.ui.text.UiTextLayout
import java.util.*
import kotlin.math.abs

data class UiRect(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
) {
    fun contains(px: Float, py: Float): Boolean = px >= x && py >= y && px <= x + width && py <= y + height

    /** Whether this rectangle shares any area with [other] (touching edges alone do not count). */
    fun overlaps(other: UiRect): Boolean =
        x < other.x + other.width && other.x < x + width && y < other.y + other.height && other.y < y + height

    companion object {
        val Zero = UiRect(0f, 0f, 0f, 0f)
    }
}


/** Rendering and pointer clipping use the same screen-space scissor. */
internal fun transformedLocalRect(rect: UiRect, transform: UiMatrix4): UiRect {
    val topLeft = transform.transform(rect.x, rect.y)
    val bottomRight = transform.transform(rect.x + rect.width, rect.y + rect.height)
    if (transform.isAxisAligned) return UiRect(
        minOf(topLeft.x, bottomRight.x), minOf(topLeft.y, bottomRight.y),
        abs(bottomRight.x - topLeft.x), abs(bottomRight.y - topLeft.y),
    )
    val bottomLeft = transform.transform(rect.x, rect.y + rect.height)
    val topRight = transform.transform(rect.x + rect.width, rect.y)
    val left = minOf(topLeft.x, bottomLeft.x, bottomRight.x, topRight.x)
    val top = minOf(topLeft.y, bottomLeft.y, bottomRight.y, topRight.y)
    val right = maxOf(topLeft.x, bottomLeft.x, bottomRight.x, topRight.x)
    val bottom = maxOf(topLeft.y, bottomLeft.y, bottomRight.y, topRight.y)
    return UiRect(left, top, (right - left).coerceAtLeast(0f), (bottom - top).coerceAtLeast(0f))
}

data class UiLayoutNode(
    val node: UiNode,
    val rect: UiRect,
    val content: UiRect,
    val clip: UiRect?,
    val outerClip: UiRect? = null,
    val overflowClip: UiRect = content,
    val worldTransform: UiMatrix4,
    val inputTransform: UiMatrix4,
    val needsFramebuffer: Boolean,
    val insideFramebuffer: Boolean = false,
    val scrollOffset: UiScrollOffset = UiScrollOffset.Zero,
    val scrollRange: UiScrollOffset = UiScrollOffset.Zero,
    val scrollArea: UiRect = content,
    val textLayout: UiTextLayout? = null,
    val inlineDecoration: InlineGroupDecoration? = null,
    val subtreeRevision: Long = 0L,
    val anchor: UiAnchorPlacement? = null,
)

data class UiLayoutResult(
    val root: UiNode,
    val nodes: Map<UiNode, UiLayoutNode>,
    val traversalOrder: List<UiNode> = nodes.keys.toList(),
    /** Framework-synthesized scrollbars per scroll container (not part of node.children). */
    val scrollbars: Map<UiNode, List<ScrollbarNode>> = emptyMap(),
    /** Child edges captured by the layout pass. Completed frames never traverse the live Compose tree. */
    val childrenByNode: Map<UiNode, List<UiNode>> = snapshotVisibleChildren(nodes),
    /** Containers whose descendants can escape their layout slots. */
    val anchorAncestors: Set<UiNode> = emptySet(),
) {
    operator fun get(node: UiNode): UiLayoutNode = nodes.getValue(node)

    fun childrenOf(node: UiNode): List<UiNode> = childrenByNode[node].orEmpty()
}

internal fun snapshotVisibleChildren(
    layouts: Map<UiNode, UiLayoutNode>,
    known: Map<UiNode, List<UiNode>> = emptyMap(),
    childrenOf: (UiNode) -> List<UiNode> = { node -> node.children },
): Map<UiNode, List<UiNode>> {
    val result = IdentityHashMap<UiNode, List<UiNode>>()
    for (node in layouts.keys) {
        val knownChildren = known[node]
        if (knownChildren != null) {
            result[node] = knownChildren
            continue
        }
        val source = childrenOf(node)
        if (source.isEmpty()) continue
        var visible: ArrayList<UiNode>? = null
        for (child in source) {
            if (child !in layouts) continue
            (visible ?: ArrayList<UiNode>(source.size).also { visible = it }).add(child)
        }
        val children = visible ?: continue
        if (children.size > 1 && children.any { it.resolvedSnapshot.layer != children[0].resolvedSnapshot.layer }) {
            children.sortBy { it.resolvedSnapshot.layer }
        }
        result[node] = children
    }
    return result
}

internal data class UiScrollbarReserve(
    val vertical: Boolean = false,
    val horizontal: Boolean = false,
) {
    val active: Boolean get() = vertical || horizontal

    companion object {
        val None = UiScrollbarReserve()
    }
}

internal data class LayoutSize(val width: Float, val height: Float)

internal data class MeasuredChild(
    val node: UiNode,
    val style: UiComputedStyle,
    val size: LayoutSize,
    val margin: ResolvedUiInsets,
)

internal data class NodeBoxes(
    val scrollArea: UiRect,
    val content: UiRect,
)


internal data class ResolvedUiInsets(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val horizontal: Float get() = left + right
    val vertical: Float get() = top + bottom
}

/** Where the node is on the screen. */
fun UiLayoutNode.shownRect(): UiRect =
    transformedLocalRect(UiRect(0f, 0f, rect.width, rect.height), inputTransform)
