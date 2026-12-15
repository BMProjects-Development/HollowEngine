package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import java.util.UUID
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.layout.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
import ru.hollowhorizon.hollowengine.client.ui.style.imageSlice
import ru.hollowhorizon.hollowengine.common.ui.scene.UiImage
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSize
import kotlin.math.*

internal fun snapAxis(delta: Float, points: List<Float>, guides: List<Float>, tolerance: Float): Float {
    var best = tolerance
    var result = delta
    for (point in points) for (guide in guides) {
        val correction = guide - point - delta
        if (abs(correction) < best) {
            best = abs(correction)
            result = guide - point
        }
    }
    return result
}

private fun List<UiVec3>.guides(axis: (UiVec3) -> Float): List<Float> {
    if (isEmpty()) return emptyList()
    val a = minOf(axis)
    val b = maxOf(axis)
    return listOf(a, (a + b) / 2f, b)
}

internal class SurfaceGesture(
    private val state: SceneEditorState,
    private val node: SceneObject,
    private val image: EditorSurfaceFrame,
    private val geometry: WidgetGeometry,
    private val press: UiVec3,
    val kind: SurfaceHandle,
) {
    val address = node.address
    private val pose = SurfacePose(state, node)
    private val session = state.animations.session
    private val item = geometry.item
    private val available = item.availableIn(geometry.parent.content)
    private val inverse = geometry.basis.inverse()
    private val local = item.inputTransform.inverse()
    private val pivot = geometry.pivot.let { item.inputTransform.project(it.x, it.y) }
    private val resizing = kind.resize
    var guideX: Float? = null
        private set
    var guideY: Float? = null
        private set
    private val component: Component? = when (kind) {
        SurfaceHandle.SLICE_LEFT, SurfaceHandle.SLICE_RIGHT, SurfaceHandle.SLICE_TOP, SurfaceHandle.SLICE_BOTTOM ->
            node.componentOfType<UiImage>()
        SurfaceHandle.ORBIT -> node.componentOfType<UiSceneView>()
        SurfaceHandle.SELF, SurfaceHandle.TARGET -> node.componentOfType<UiAnchor>()
        SurfaceHandle.PIVOT -> node.componentOfType<UiPivot>()
        else -> if (resizing) node.componentOfType<UiSize>() else null
    }
    private val id = component?.componentId ?: if (resizing) UUID.randomUUID() else null
    private val start = component?.let { (state.animations.inspectorSpec(node, it.componentId, it) as Component).cloneConfig() }
        ?: if (resizing) UiSize() else null
    private val corners = item.corners()
    private val guides = buildList {
        val parent = geometry.parent
        val content = parent.content
        val x = content.x - parent.rect.x
        val y = content.y - parent.rect.y
        add(listOfNotNull(parent.inputTransform.project(x, y), parent.inputTransform.project(x + content.width, y),
            parent.inputTransform.project(x, y + content.height), parent.inputTransform.project(x + content.width, y + content.height)))
        for (sibling in node.parent?.children.orEmpty()) {
            if (sibling !== node) image.layouts[sibling.address]?.let { add(it.corners()) }
        }
    }
    private val xGuides = guides.flatMap { it.guides(UiVec3::x) }
    private val yGuides = guides.flatMap { it.guides(UiVec3::y) }

    fun valid() = !node.isRemoved && node.address == address && session === state.animations.session &&
        (component == null || id != null && node.componentEnabled(id))

    fun drag(totalX: Float, totalY: Float, bypassSnap: Boolean = false, uniform: Boolean = false) {
        if (!valid()) {
            state.ui.cancel()
            return
        }
        val scale = image.view.scale
        var dx = totalX / scale
        var dy = totalY / scale
        guideX = null
        guideY = null
        val snapping = state.ui.snapping && !bypassSnap
        if (snapping && (kind == SurfaceHandle.MOVE || resizing)) {
            val points = if (resizing) listOfNotNull(item.inputTransform.project(
                item.rect.width * (kind.horizontal + 1) / 2f, item.rect.height * (kind.vertical + 1) / 2f))
            else corners
            val xs = points.guides(UiVec3::x)
            val ys = points.guides(UiVec3::y)
            if (!resizing || kind.horizontal != 0) {
                dx = snapAxis(dx, xs, xGuides, 5f / scale)
                guideX = xGuides.firstOrNull { guide -> xs.any { abs(it + dx - guide) < 0.001f } }
            }
            if (!resizing || kind.vertical != 0) {
                dy = snapAxis(dy, ys, yGuides, 5f / scale)
                guideY = yGuides.firstOrNull { guide -> ys.any { abs(it + dy - guide) < 0.001f } }
            }
        }
        val end = UiVec3(press.x + dx, press.y + dy)
        when (kind) {
            SurfaceHandle.ORBIT -> if (start is UiSceneView && id != null) {
                val turn = start.cameraRotation
                state.ui.edits.change(node, id, start.edited {
                    cameraRotation = Vec3f((turn.x + totalY * 0.35f).coerceIn(-89f, 89f), turn.y + totalX * 0.35f, turn.z)
                })
            }
            SurfaceHandle.MOVE -> {
                val a = inverse?.project(press.x, press.y) ?: return
                val b = inverse.project(end.x, end.y) ?: return
                pose.move(b.x - a.x, b.y - a.y)
            }
            SurfaceHandle.ROTATE, SurfaceHandle.SCALE -> {
                val center = pivot?.let { inverse?.project(it.x, it.y) } ?: return
                val a = inverse?.project(press.x, press.y) ?: return
                val b = inverse.project(end.x, end.y) ?: return
                val ax = a.x - center.x
                val ay = a.y - center.y
                val bx = b.x - center.x
                val by = b.y - center.y
                if (hypot(ax, ay) < 0.001f) return
                if (kind == SurfaceHandle.ROTATE) pose.rotate(atan2(ax * by - ay * bx, ax * bx + ay * by) * 180f / PI.toFloat())
                else pose.scale((hypot(bx, by) / hypot(ax, ay)).coerceAtLeast(0.001f))
            }
            else -> updateComponent(end, snapping, uniform && kind.corner)
        }
    }

    private fun updateComponent(end: UiVec3, snapping: Boolean, uniform: Boolean) {
        val id = id ?: return
        val target = kind == SurfaceHandle.TARGET
        val matrix = if (target) geometry.target?.inputTransform?.inverse() else local
        val a = matrix?.project(press.x, press.y) ?: return
        val b = matrix.project(end.x, end.y) ?: return
        val dx = b.x - a.x
        val dy = b.y - a.y
        val rect = if (target) geometry.targetRect ?: return else item.rect
        fun fraction(start: Float, delta: Float, length: Float): Float {
            if (length <= 0f) return start
            val v = (start + delta / length).coerceIn(0f, 1f)
            if (!snapping) return v
            val step = (v * 2f).roundToInt() / 2f
            return if (abs(step - v) * length * image.view.scale < 5f) step else v
        }
        val next = when (start) {
            is UiSize -> start.edited {
                var dw = dx * kind.horizontal
                var dh = dy * kind.vertical
                if (uniform && rect.width > 0 && rect.height > 0) {
                    val factor = if (abs(dw / rect.width) > abs(dh / rect.height)) dw / rect.width else dh / rect.height
                    dw = rect.width * factor
                    dh = rect.height * factor
                }
                val w = max(1f, rect.width + dw)
                val h = max(1f, rect.height + dh)
                val fillWidth = snapping && abs(w - available.width) < 0.01f
                val fillHeight = snapping && abs(h - available.height) < 0.01f
                fun resize(value: UiLength?, pixels: Float, reference: Float, fill: Boolean, relative: Boolean): UiLength {
                    if (fill) return UiLength.Fill
                    if ((relative || value is UiLength.Percent) && reference > 0f) return UiLength.Percent(pixels / reference)
                    if (kind.corner && value?.isContentSized == true && !uniform) return value
                    return pixels.px
                }
                with(SceneStyleModifiers) {
                    if (kind.horizontal != 0 || fillHeight) write(this@edited, UiProps.Width,
                        resize(read(start, UiProps.Width), w, available.width, fillWidth, fillHeight))
                    if (kind.vertical != 0 || fillWidth) write(this@edited, UiProps.Height,
                        resize(read(start, UiProps.Height), h, available.height, fillHeight, fillWidth))
                }
            }
            is UiImage -> start.edited {
                val value = start.slice ?: item.node.resolvedSnapshot.imageSlice
                fun moved(v: UiLength, opposite: UiLength, delta: Float, length: Float): UiLength {
                    val limit = (length - opposite.resolve(length)).coerceAtLeast(0f)
                    val px = (v.resolve(length) + delta).coerceIn(0f, limit)
                    return if (v is UiLength.Percent && length > 0) UiLength.Percent(px / length) else px.px
                }
                slice = when (kind) {
                    SurfaceHandle.SLICE_LEFT -> value.copy(left = moved(value.left, value.right, dx, rect.width))
                    SurfaceHandle.SLICE_RIGHT -> value.copy(right = moved(value.right, value.left, -dx, rect.width))
                    SurfaceHandle.SLICE_TOP -> value.copy(top = moved(value.top, value.bottom, dy, rect.height))
                    SurfaceHandle.SLICE_BOTTOM -> value.copy(bottom = moved(value.bottom, value.top, -dy, rect.height))
                    else -> value
                }
            }
            is UiAnchor -> start.edited {
                val p = if (target) targetPoint else selfPoint
                val point = AnchorPoint(fraction(p.x, dx, rect.width), fraction(p.y, dy, rect.height))
                if (target) targetPoint = point else selfPoint = point
            }
            is UiPivot -> start.edited {
                if (rect.width <= 0 || rect.height <= 0) return
                val p = geometry.pivot
                val pivot = SceneStyleModifiers.read(start, UiProps.Pivot) ?: UiTransformPivot.Center
                SceneStyleModifiers.write(this, UiProps.Pivot, pivot.copy(
                    UiLength.Percent(fraction(p.x / rect.width, dx, rect.width)),
                    UiLength.Percent(fraction(p.y / rect.height, dy, rect.height)),
                ))
            }
            else -> return
        }
        val offset = if (state.ui.keep && (next is UiAnchor || next is UiPivot)) {
            geometry.compensation(node, next, image) ?: run {
                state.ui.warning = "locked"
                return
            }
        } else null
        if (next is UiSize) {
            val width = SceneStyleModifiers.read(next, UiProps.Width)?.resolve(available.width, rect.width) ?: rect.width
            val height = SceneStyleModifiers.read(next, UiProps.Height)?.resolve(available.height, rect.height) ?: rect.height
            state.ui.edits.write(node, id, next)
            geometry.resizeOffset(width, height, kind)?.let { pose.move(it.x, it.y) }
        }
        else state.gizmoHost(address)?.editComponent(node, id, next, "surface:$id")
        if (offset != null) pose.move(offset.x, offset.y)
    }
}
