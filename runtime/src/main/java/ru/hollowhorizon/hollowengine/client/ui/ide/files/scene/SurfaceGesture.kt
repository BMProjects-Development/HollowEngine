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
    var guideX: AxisSnap? = null
        private set
    var guideY: AxisSnap? = null
        private set
    private val component = when (kind) {
        SurfaceHandle.SLICE_LEFT, SurfaceHandle.SLICE_RIGHT, SurfaceHandle.SLICE_TOP, SurfaceHandle.SLICE_BOTTOM ->
            node.configEntry<UiImage>()
        SurfaceHandle.ORBIT -> node.configEntry<UiSceneView>()
        SurfaceHandle.SELF, SurfaceHandle.TARGET -> node.configEntry<UiAnchor>()
        SurfaceHandle.PIVOT -> node.configEntry<UiPivot>()
        else -> if (resizing) node.configEntry<UiSize>() else null
    }
    private val id = component?.key ?: if (resizing) UUID.randomUUID() else null
    private val start = component?.let { state.config(node, it.key) }
        ?: if (resizing) ComponentConfig.of<UiSize>() else null
    private val handle = if (resizing) item.inputTransform.project(
        item.rect.width * (kind.horizontal + 1) / 2f, item.rect.height * (kind.vertical + 1) / 2f,
    ) else null
    private val xGuides: SurfaceSnapAxis
    private val yGuides: SurfaceSnapAxis

    init {
        val parent = geometry.parent
        val content = parent.content
        val bounds = transformedLocalRect(content.copy(x = content.x - parent.rect.x, y = content.y - parent.rect.y),
            parent.inputTransform)
        val siblings = node.parent?.children.orEmpty().mapNotNull { sibling ->
            if (sibling === node) null else image.layouts[sibling.address]?.shownRect()
        }
        val subject = item.shownRect()
        xGuides = SurfaceSnapAxis(bounds, subject, siblings, horizontal = true)
        yGuides = SurfaceSnapAxis(bounds, subject, siblings, horizontal = false)
    }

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
            val acrossX = if (resizing && kind.vertical == 0) 0f else dy
            val acrossY = if (resizing && kind.horizontal == 0) 0f else dx
            if (!resizing || kind.horizontal != 0) {
                guideX = xGuides.snap(dx, acrossX, kind.horizontal, kind.vertical, 5f / scale, handle?.x)
            }
            if (!resizing || kind.vertical != 0) {
                guideY = yGuides.snap(dy, acrossY, kind.vertical, kind.horizontal, 5f / scale, handle?.y)
            }
            dx = guideX?.delta ?: dx
            dy = guideY?.delta ?: dy
        }
        val end = UiVec3(press.x + dx, press.y + dy)
        when (kind) {
            SurfaceHandle.ORBIT -> if (start?.isType<UiSceneView>() == true && start.complete && id != null) {
                val turn = start[UiSceneView::cameraRotation]
                state.ui.edits.change(node, id, start.with(UiSceneView::cameraRotation,
                    Vec3f((turn.x + totalY * 0.35f).coerceIn(-89f, 89f), turn.y + totalX * 0.35f, turn.z)
                ))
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
        val start = start ?: return
        val next = when (start.type.type) {
            UiSize::class -> {
                var dw = dx * kind.horizontal
                var dh = dy * kind.vertical
                if (uniform && rect.width > 0 && rect.height > 0) {
                    val factor = if (abs(dw / rect.width) > abs(dh / rect.height)) dw / rect.width else dh / rect.height
                    if (abs(dw - rect.width * factor) > 0.001f) guideX = null
                    if (abs(dh - rect.height * factor) > 0.001f) guideY = null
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
                    var result = start
                    if (kind.horizontal != 0 || fillHeight) result = write(result, UiProps.Width,
                        resize(read(start, UiProps.Width), w, available.width, fillWidth, fillHeight))
                    if (kind.vertical != 0 || fillWidth) result = write(result, UiProps.Height,
                        resize(read(start, UiProps.Height), h, available.height, fillHeight, fillWidth))
                    result
                }
            }
            UiImage::class -> {
                val value = start[UiImage::slice] ?: item.node.resolvedSnapshot.imageSlice
                fun moved(v: UiLength, opposite: UiLength, delta: Float, length: Float): UiLength {
                    val limit = (length - opposite.resolve(length)).coerceAtLeast(0f)
                    val px = (v.resolve(length) + delta).coerceIn(0f, limit)
                    return if (v is UiLength.Percent && length > 0) UiLength.Percent(px / length) else px.px
                }
                start.with(UiImage::slice, when (kind) {
                    SurfaceHandle.SLICE_LEFT -> value.copy(left = moved(value.left, value.right, dx, rect.width))
                    SurfaceHandle.SLICE_RIGHT -> value.copy(right = moved(value.right, value.left, -dx, rect.width))
                    SurfaceHandle.SLICE_TOP -> value.copy(top = moved(value.top, value.bottom, dy, rect.height))
                    SurfaceHandle.SLICE_BOTTOM -> value.copy(bottom = moved(value.bottom, value.top, -dy, rect.height))
                    else -> value
                })
            }
            UiAnchor::class -> {
                if (!start.complete) return
                val field = if (target) UiAnchor::targetPoint else UiAnchor::selfPoint
                val p = start[field]
                val point = AnchorPoint(fraction(p.x, dx, rect.width), fraction(p.y, dy, rect.height))
                start.with(field, point)
            }
            UiPivot::class -> {
                if (rect.width <= 0 || rect.height <= 0) return
                val p = geometry.pivot
                val pivot = SceneStyleModifiers.read(start, UiProps.Pivot) ?: UiTransformPivot.Center
                SceneStyleModifiers.write(start, UiProps.Pivot, pivot.copy(
                    UiLength.Percent(fraction(p.x / rect.width, dx, rect.width)),
                    UiLength.Percent(fraction(p.y / rect.height, dy, rect.height)),
                ))
            }
            else -> return
        }
        val offset = if (state.ui.keep && (next.isType<UiAnchor>() || next.isType<UiPivot>())) {
            geometry.compensation(node, next, image) ?: run {
                state.ui.warning = "locked"
                return
            }
        } else null
        if (next.isType<UiSize>()) {
            val width = SceneStyleModifiers.read(next, UiProps.Width)?.resolve(available.width, rect.width) ?: rect.width
            val height = SceneStyleModifiers.read(next, UiProps.Height)?.resolve(available.height, rect.height) ?: rect.height
            state.ui.edits.write(node, id, next)
            geometry.resizeOffset(width, height, kind)?.let { pose.move(it.x, it.y) }
        }
        else state.editConfig(node, id, next, "surface:$id")
        if (offset != null) pose.move(offset.x, offset.y)
    }
}
