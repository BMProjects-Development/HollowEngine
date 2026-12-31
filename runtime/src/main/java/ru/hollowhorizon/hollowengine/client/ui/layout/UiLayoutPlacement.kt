package ru.hollowhorizon.hollowengine.client.ui.layout

import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollOffset
import ru.hollowhorizon.hollowengine.client.ui.style.*

internal fun UiComputedStyle.placedTransform(
    rect: UiRect, parentRect: UiRect, parent: UiMatrix4, anchor: UiAnchorPlacement? = null,
): UiMatrix4 {
    val localX = if (anchor == null) rect.x - parentRect.x else 0f
    val localY = if (anchor == null) rect.y - parentRect.y else 0f
    val base = if (anchor == null) parent else parent * anchor.matrix
    val style = transform
    val pose = this[UiProps.ScenePose]
    if (style.isTranslationOnly && pose?.isTranslationOnly != false) {
        return base.translated(
            localX + style.translate.x + (pose?.translate?.x ?: 0f),
            localY + style.translate.y + (pose?.translate?.y ?: 0f),
            position.z + style.translate.z + (pose?.translate?.z ?: 0f),
        )
    }
    val pivot = style.pivot.resolve(rect.width, rect.height)
    val local = if (pose == null) style.matrix(pivot, localX, localY, position.z)
    else pose.matrix(pivot, localX, localY, position.z) * style.matrix(pivot)
    return base * local
}

internal fun UiComputedStyle.placedClip(
    rect: UiRect, overflow: UiRect, parent: UiRect?, transform: UiMatrix4,
): UiRect? {
    if (!clip && !scrollable) return parent
    val local = overflow.copy(x = overflow.x - rect.x, y = overflow.y - rect.y)
    return parent.intersect(transformedLocalRect(local, transform))
}

internal fun UiComputedStyle.needsLayer(node: UiNode, matrix: UiMatrix4, inside: Boolean): Boolean =
    opacity > 0f && (
        opacity < 1f && node.children.isNotEmpty() ||
            (transform.needsFramebuffer || this[UiProps.ScenePose]?.needsFramebuffer == true) && !node.drawsInSpace() ||
            !inside && node.requiresTextLayer(matrix) ||
            filter.requiresLayer || backdropFilter.requiresLayer || clipShape != null && clip
        )

internal fun UiLayoutPipeline.placeNodeNow(
    node: UiNode,
    resolved: UiNode,
    rect: UiRect,
    parentRect: UiRect,
    parentClip: UiRect?,
    parentTransform: UiMatrix4,
    insideFramebuffer: Boolean,
    scrollbarReserves: Map<UiNode, UiScrollbarReserve>,
    layouts: MutableMap<UiNode, UiLayoutNode>,
) {
    val profile = activeProfile
    val deferred = resolved.layoutState.anchorPlan?.affects(node) == true
    if (profile != null) {
        profile.placedNodes++
        if (!deferred) profile.matrixCalculations++
    }
    val style = resolved[node]
    val transform = if (deferred) UiMatrix4.identity() else style.placedTransform(rect, parentRect, parentTransform)
    val inputTransform = transform.plane()
    val placed = reusableLayout?.nodes?.get(node)
    if (placed != null && placed.isValidFor(node, rect, parentClip, transform, insideFramebuffer, deferred)) {
        reusePlacedSubtree(node, reusableLayout!!, layouts)
        return
    }
    val boxes = nodeBoxes(rect, style, scrollbarReserves[node] ?: UiScrollbarReserve.None)
    val scrollOffset = style.scroll?.state?.offset ?: UiScrollOffset.Zero
    val textLayout = (node as? SpanNode)?.lineLayout
    val overflowClip = overflowClipRect(rect, style, boxes.content)
    val clip = if (deferred) null else style.placedClip(rect, overflowClip, parentClip, inputTransform)
    val needsFramebuffer = !deferred && style.needsLayer(node, transform, insideFramebuffer)
    if (profile != null) {
        if (needsFramebuffer) profile.framebufferNodes++
        if (textLayout != null) profile.recordTextLayout(textLayout)
    }

    layouts[node] = UiLayoutNode(
        node = node,
        rect = rect,
        content = boxes.content,
        clip = clip,
        outerClip = parentClip,
        overflowClip = overflowClip,
        worldTransform = transform,
        inputTransform = inputTransform,
        needsFramebuffer = needsFramebuffer,
        insideFramebuffer = insideFramebuffer,
        scrollOffset = scrollOffset,
        scrollArea = boxes.scrollArea,
        textLayout = textLayout,
        inlineDecoration = (node as? BaseUiNode)?.inlineDecoration,
        subtreeRevision = node.layoutState.subtreeLayoutRevision,
    )

    if (node.children.isEmpty()) return
    val viewport = if (scrollOffset == UiScrollOffset.Zero) {
        boxes.content
    } else {
        boxes.content.copy(x = boxes.content.x - scrollOffset.x, y = boxes.content.y - scrollOffset.y)
    }
    val policy = node.measurePolicy
    policy.policy().place(
        this,
        ChildPlacementScope(
            node = node,
            resolved = resolved,
            style = style,
            measurePolicy = policy,
            content = viewport,
            parentRect = rect,
            transform = transform,
            clip = clip,
            insideFramebuffer = insideFramebuffer || needsFramebuffer,
            scrollbarReserves = scrollbarReserves,
            layouts = layouts,
        ),
    )
}

/**
 * Whether this placement of [node] still stands. Text is left out: where a span wraps comes from the flow around it,
 * which a span or a nested flow cannot see from here.
 */
private fun UiLayoutNode.isValidFor(
    node: UiNode,
    rect: UiRect,
    parentClip: UiRect?,
    transform: UiMatrix4,
    insideFramebuffer: Boolean,
    deferred: Boolean,
): Boolean = subtreeRevision == node.layoutState.subtreeLayoutRevision &&
        node !is SpanNode &&
        (node.measurePolicy as? UiBuiltInMeasurePolicy)?.kind != UiBuiltInMeasurePolicyKind.INLINE_FLOW &&
        this.rect == rect &&
        (deferred || this.insideFramebuffer == insideFramebuffer &&
            outerClip == parentClip && worldTransform.sameAs(transform))

private fun UiLayoutPipeline.reusePlacedSubtree(
    node: UiNode,
    previous: UiLayoutResult,
    layouts: MutableMap<UiNode, UiLayoutNode>,
) {
    layouts[node] = previous[node]
    val children = previous.childrenByNode[node] ?: return
    reusedChildren[node] = children
    for (index in children.indices) reusePlacedSubtree(children[index], previous, layouts)
}

private fun ChildPlacementScope.unscrolled(node: UiNode, rect: UiRect): UiRect {
    val pin = node.resolvedSnapshot.scrollPinned ?: return rect
    val offset = style.scroll?.state?.offset ?: return rect
    return rect.copy(
        x = if (pin.horizontal) rect.x + offset.x else rect.x,
        y = if (pin.vertical) rect.y + offset.y else rect.y,
    )
}

internal fun UiLayoutPipeline.placeScopedNode(
    scope: ChildPlacementScope,
    node: UiNode,
    rect: UiRect,
    clip: UiRect? = scope.clip,
) {
    placeNodeNow(
        node = node,
        resolved = scope.resolved,
        rect = scope.unscrolled(node, rect),
        parentRect = scope.parentRect,
        parentClip = clip,
        parentTransform = scope.transform,
        insideFramebuffer = scope.insideFramebuffer,
        scrollbarReserves = scope.scrollbarReserves,
        layouts = scope.layouts,
    )
}
