package ru.hollowhorizon.hollowengine.client.ui.layout

import ru.hollowhorizon.hollowengine.client.ui.UiMatrix4
import ru.hollowhorizon.hollowengine.client.ui.UiVec3
import ru.hollowhorizon.hollowengine.common.ui.scene.AnchorPoint
import kotlin.math.atan2
import kotlin.math.hypot

/** The target id belongs to this presentation. Null preserves a broken explicit reference. */
internal data class UiLayoutAnchor(
    val targetId: String?,
    val targetPoint: AnchorPoint = AnchorPoint(),
    val selfPoint: AnchorPoint = AnchorPoint(),
    val inheritPosition: Boolean = true,
    val inheritRotation: Boolean = false,
    val inheritScale: Boolean = false,
) {
    val dependencyId get() = targetId.takeIf { inheritPosition || inheritRotation || inheritScale }
}

enum class UiAnchorIssue { MISSING_TARGET, CYCLE, SINGULAR, PERSPECTIVE, INVALID_POINT }

/** Parent-local placement before the scene pose and style transform. */
class UiAnchorPlacement internal constructor(
    val matrix: UiMatrix4,
    val issue: UiAnchorIssue? = null,
) {
    /** Translation delta in the new anchor basis that keeps a chosen screen point fixed. */
    fun offsetDelta(parent: UiMatrix4, before: UiVec3, after: UiVec3): UiVec3? {
        if (issue != null && issue != UiAnchorIssue.PERSPECTIVE) return null
        val inverse = (parent * matrix).plane().inverse() ?: return null
        val start = inverse.project(before.x, before.y) ?: return null
        val end = inverse.project(after.x, after.y) ?: return null
        return UiVec3(start.x - end.x, start.y - end.y)
    }
}

private fun AnchorPoint.valid() = x in 0f..1f && y in 0f..1f

internal fun UiLayoutAnchor.resolve(
    widget: UiLayoutNode, parent: UiLayoutNode, target: UiLayoutNode?, cycle: Boolean,
): UiAnchorPlacement {
    val rect = widget.rect
    val x = rect.x - parent.rect.x
    val y = rect.y - parent.rect.y
    fun fallback(issue: UiAnchorIssue? = null) = UiAnchorPlacement(UiMatrix4.translation(x, y, 0f), issue)
    if (!inheritPosition && !inheritRotation && !inheritScale) return fallback()
    if (cycle) return fallback(UiAnchorIssue.CYCLE)
    if (target == null) return fallback(UiAnchorIssue.MISSING_TARGET)
    if (!selfPoint.valid() || !targetPoint.valid()) return fallback(UiAnchorIssue.INVALID_POINT)

    val relative = if (target === parent) UiMatrix4.identity() else {
        val inverse = parent.inputTransform.inverse() ?: return fallback(UiAnchorIssue.SINGULAR)
        inverse * target.inputTransform
    }
    val m = relative.toMatrix4f()
    val determinant = m.determinant()
    if (!determinant.isFinite() || determinant == 0f) return fallback(UiAnchorIssue.SINGULAR)
    val sx = rect.width * selfPoint.x
    val sy = rect.height * selfPoint.y
    val anchor = if (!inheritPosition) UiVec3(x + sx, y + sy) else {
        val bounds = if (target === parent) parent.content else target.rect
        val tx = bounds.x - target.rect.x + targetPoint.x * bounds.width
        val ty = bounds.y - target.rect.y + targetPoint.y * bounds.height
        relative.project(tx, ty) ?: return fallback(UiAnchorIssue.SINGULAR)
    }
    var matrix = UiMatrix4.translation(anchor.x, anchor.y, 0f)
    var issue: UiAnchorIssue? = null
    if (inheritRotation || inheritScale) {
        if (relative.hasPlanarPerspective) {
            issue = UiAnchorIssue.PERSPECTIVE
        } else {
            // Orthogonalize the projected axes. Reflection belongs to the signed Y scale.
            val xx = m.m00() / m.m33()
            val xy = m.m01() / m.m33()
            val length = hypot(xx, xy)
            val height = (xx * m.m11() - xy * m.m10()) / (length * m.m33())
            if (!length.isFinite() || !height.isFinite() || length == 0f || height == 0f)
                return fallback(UiAnchorIssue.SINGULAR)
            if (inheritRotation) matrix *= UiMatrix4.rotationZ(atan2(xy, xx))
            if (inheritScale) matrix *= UiMatrix4.scale(length, height, 1f)
        }
    }
    return UiAnchorPlacement(matrix.translated(-sx, -sy), issue)
}
