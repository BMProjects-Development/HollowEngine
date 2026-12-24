package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.layout.*
import ru.hollowhorizon.hollowengine.client.ui.render.isSliced
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.client.ui.style.*
import ru.hollowhorizon.hollowengine.client.ui.UiAlign
import ru.hollowhorizon.hollowengine.common.animation.NodeTrackProperty
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSize
import ru.hollowhorizon.hollowengine.common.utils.math.*
import java.util.UUID
import kotlin.math.*

internal enum class SurfaceHandle(val horizontal: Int = 0, val vertical: Int = 0) {
    MOVE, ORBIT, ROTATE, SCALE, SELF, TARGET, PIVOT,
    SLICE_LEFT, SLICE_RIGHT, SLICE_TOP, SLICE_BOTTOM,
    TOP_LEFT(-1, -1), TOP(0, -1), TOP_RIGHT(1, -1), WIDTH(1, 0),
    RESIZE(1, 1), HEIGHT(0, 1), BOTTOM_LEFT(-1, 1), LEFT(-1, 0);

    val slice get() = this == SLICE_LEFT || this == SLICE_RIGHT || this == SLICE_TOP || this == SLICE_BOTTOM
    val resize get() = horizontal != 0 || vertical != 0
    val corner get() = horizontal != 0 && vertical != 0
}

internal data class SurfaceKnob(
    val kind: SurfaceHandle,
    val point: UiVec3,
    val guide: Pair<UiVec3, UiVec3>? = null,
    val sizeScale: Float = 1f,
) {
    companion object {
        const val HIT_RADIUS = 5f
        const val RADIUS = 3f
    }
}

internal fun UiLayoutNode.marginIn(parent: UiRect) =
    node.resolvedSnapshot.margin.resolve(parent.width, parent.height)

/** Percentage sizes use the space left after margins, as in HollowUi's layout pass. */
internal fun UiLayoutNode.availableIn(parent: UiRect): UiRect {
    val margin = marginIn(parent)
    return UiRect(parent.x + margin.left, parent.y + margin.top,
        (parent.width - margin.horizontal).coerceAtLeast(0f), (parent.height - margin.vertical).coerceAtLeast(0f))
}

internal fun UiLayoutNode.corners() = listOfNotNull(
    inputTransform.project(0f, 0f), inputTransform.project(rect.width, 0f),
    inputTransform.project(rect.width, rect.height), inputTransform.project(0f, rect.height),
)

internal class SurfaceEdits(private val state: SceneEditorState) {
    var preferred by mutableStateOf(SurfaceHandle.SELF)
    private val ui get() = state.ui
    private val selected get() = state.selectedAddress?.let(state.vfxDocument::node)

    fun handles(image: EditorSurfaceFrame): List<SurfaceKnob> {
        val node = selected ?: return emptyList()
        val widget = geometry(image, node) ?: return emptyList()
        val resize = !node.hasType<UiSize>(true) || node.hasType<UiSize>()
        return widget.handles(image.view.scale, resize, node.hasType<UiPivot>(), ui.scaling)
            .sortedBy { it.kind != preferred }
    }

    private fun geometry(image: EditorSurfaceFrame, node: SceneObject): WidgetGeometry? {
        if (!node.hasType<UiWidget>()) return null
        val item = image.layouts[node.address] ?: return null
        val parent = image.parentOf(node) ?: return null
        val anchor = state.preview.node(node.address)?.componentOfType<UiAnchor>()
        val target = anchor?.refAddress("target")?.let(node::resolveAddress)?.address
        return WidgetGeometry(item, parent, anchor, if (anchor?.refAddress("target") == null) parent else image.layouts[target])
    }

    fun begin(image: EditorSurfaceFrame, address: SceneAddress, press: UiVec3, kind: SurfaceHandle): SurfaceGesture? {
        val node = state.vfxDocument.node(address) ?: return null
        val geometry = geometry(image, node) ?: return null
        if (state.preview.node(node.address)?.let(SceneConstraintSolver::hasEffectiveConstraint) == true || geometry.basis.inverse() == null) {
            ui.warning = "locked"
            return null
        }
        return SurfaceGesture(state, node, image, geometry, press, kind)
    }

    private fun live(node: SceneObject) = !node.isRemoved && !node.scene.isClosed &&
        state.vfxDocument.node(node.address) === node

    fun write(node: SceneObject, id: UUID, next: ComponentConfig) {
        if (!live(node)) return
        if (node.component(id) != null) change(node, id, next)
        else {
            val data = SceneComponentData.encode(next, true) ?: return
            state.prefabDocument.edit(SceneEdit.Component(node.address, id, null, data))
        }
    }

    fun retarget(target: SceneObject) {
        val node = selected ?: return
        val id = node.configEntry<UiAnchor>()?.key ?: return
        if (dependsOn(target, node) || UiHierarchy.surfaceOf(node) !== UiHierarchy.surfaceOf(target) ||
            target !== node.parent && !target.hasType<UiWidget>(true)
        ) {
            ui.warning = "bad_target"
            return
        }
        val address = if (target === node.parent) null else node.targetAddressOf(target)
        val shown = state.config(node, id) ?: return
        change(node, id, shown.with("target", address))
    }

    private fun dependsOn(target: SceneObject, node: SceneObject): Boolean {
        val visited = hashSetOf<SceneObject>()
        fun visit(current: SceneObject?): Boolean {
            if (current == null || !visited.add(current)) return false
            if (current === node || visit(current.parent)) return true
            val anchor = current.config<UiAnchor>() ?: return false
            return (listOf("inheritPosition", "inheritRotation", "inheritScale").any { anchor[it] != false }) &&
                visit(anchor.refAddress("target")?.let(current::resolveAddress))
        }
        return visit(target)
    }

    fun change(node: SceneObject, id: UUID, next: ComponentConfig, mergeKey: String? = "value") {
        if (!live(node) || node.component(id) == null) return
        val image = ui.current
        val offset = if (ui.mode == SurfaceMode.UI && ui.keep && (next.isType<UiAnchor>() || next.isType<UiPivot>())) {
            val delta = image?.let { geometry(it, node)?.compensation(node, next, it) }
            if (delta == null || state.preview.node(node.address)?.let(SceneConstraintSolver::hasEffectiveConstraint) == true) {
                ui.warning = "locked"
                return
            }
            delta
        } else null
        ui.warning = null
        val key = mergeKey?.let { "surface:${node.address}:$id:$it" }
        if (offset == null) {
            state.editConfig(node, id, next, key)
        } else state.prefabDocument.history.transaction {
            val pose = SurfacePose(state, node)
            state.editConfig(node, id, next, key)
            pose.move(offset.x, offset.y)
        }
    }
}

internal class WidgetGeometry(
    val item: UiLayoutNode,
    val parent: UiLayoutNode,
    val anchor: UiAnchor?,
    val target: UiLayoutNode?,
) {
    val basis = (item.anchor?.let { parent.worldTransform * it.matrix } ?: parent.worldTransform).plane()
    private val style = item.node.resolvedSnapshot
    val pivot = style.transform.pivot.resolve(item.rect.width, item.rect.height)
    val targetRect = target?.let {
        if (it === parent) it.content.copy(x = it.content.x - it.rect.x, y = it.content.y - it.rect.y)
        else it.rect.copy(x = 0f, y = 0f)
    }

    fun handles(scale: Float, resize: Boolean, showPivot: Boolean, scaling: Boolean) = buildList {
        val w = item.rect.width
        val h = item.rect.height
        fun knob(kind: SurfaceHandle, x: Float, y: Float, transform: UiMatrix4 = item.inputTransform) {
            transform.project(x, y)?.let { add(SurfaceKnob(kind, it)) }
        }
        if (resize || scaling) addSizeHandles(scale, scaling)
        if (style.image != null && style.imageFit.isSliced && !style.image.orEmpty().endsWith(".svg", true)) {
            val slice = style.imageSlice.resolve(w, h)
            fun guide(kind: SurfaceHandle, x: Float, y: Float, dx: Float, dy: Float) {
                val a = item.inputTransform.project(x, y) ?: return
                val b = item.inputTransform.project(x + dx, y + dy) ?: return
                val p = item.inputTransform.project(x + dx / 3, y + dy / 3) ?: return
                add(SurfaceKnob(kind, p, a to b))
            }
            if (style.imageFit != UiImageFit.THREE_SLICE_VERTICAL) {
                guide(SurfaceHandle.SLICE_LEFT, slice.left.coerceIn(0f, w), 0f, 0f, h)
                guide(SurfaceHandle.SLICE_RIGHT, (w - slice.right).coerceIn(0f, w), 0f, 0f, h)
            }
            if (style.imageFit != UiImageFit.THREE_SLICE_HORIZONTAL) {
                guide(SurfaceHandle.SLICE_TOP, 0f, slice.top.coerceIn(0f, h), w, 0f)
                guide(SurfaceHandle.SLICE_BOTTOM, 0f, (h - slice.bottom).coerceIn(0f, h), w, 0f)
            }
        }
        val top = item.inputTransform.project(w / 2f, 0f)
        val center = item.inputTransform.project(w / 2f, h / 2f)
        if (top != null && center != null) {
            val x = top.x - center.x
            val y = top.y - center.y
            val k = 18f / (scale * hypot(x, y).coerceAtLeast(0.01f))
            add(SurfaceKnob(SurfaceHandle.ROTATE, UiVec3(top.x + k * x, top.y + k * y)))
        }
        if (showPivot) knob(SurfaceHandle.PIVOT, pivot.x, pivot.y)
        if (anchor != null) {
            knob(SurfaceHandle.SELF, anchor.selfPoint.x * w, anchor.selfPoint.y * h)
            if (targetRect != null && target != null) knob(SurfaceHandle.TARGET,
                targetRect.x + targetRect.width * anchor.targetPoint.x,
                targetRect.y + targetRect.height * anchor.targetPoint.y, target.inputTransform)
        }
    }

    /** Keep a draggable center even when the widget is smaller than the hit targets. */
    private fun MutableList<SurfaceKnob>.addSizeHandles(scale: Float, scaling: Boolean) {
        val w = item.rect.width
        val h = item.rect.height
        val transform = item.inputTransform
        val origin = transform.project(0f, 0f) ?: return
        fun pixelsPerUnit(x: Float, y: Float): Float {
            val end = transform.project(x, y) ?: return 0f
            return hypot(end.x - origin.x, end.y - origin.y) * scale / hypot(x, y)
        }
        val sx = pixelsPerUnit(max(w, 1f), 0f)
        val sy = pixelsPerUnit(0f, max(h, 1f))
        if (!sx.isFinite() || !sy.isFinite() || sx <= 0f || sy <= 0f) return
        val width = w * sx
        val height = h * sy
        val spacing = 2f * SurfaceKnob.HIT_RADIUS
        val minSpan = spacing + 2f * SurfaceKnob.RADIUS
        val halfWidth = max(width, minSpan) / (2f * sx)
        val halfHeight = max(height, minSpan) / (2f * sy)
        val size = (min(width, height) / (2f * spacing)).coerceIn(2f / SurfaceKnob.RADIUS, 1f)

        fun addHandle(kind: SurfaceHandle, x: Int, y: Int) {
            val point = transform.project(w / 2f + x * halfWidth, h / 2f + y * halfHeight) ?: return
            add(SurfaceKnob(kind, point, sizeScale = size))
        }
        if (scaling) return addHandle(SurfaceHandle.SCALE, 1, 1)
        for (kind in SurfaceHandle.entries) {
            if (!kind.resize) continue
            if (kind.horizontal == 0 && width < 2f * spacing) continue
            if (kind.vertical == 0 && height < 2f * spacing) continue
            addHandle(kind, kind.horizontal, kind.vertical)
        }
    }

    /** Keep the corner opposite the handle fixed, including for centered anchors. */
    fun resizeOffset(width: Float, height: Float, handle: SurfaceHandle): UiVec3? {
        val rect = item.rect
        fun shift(change: Float, alignment: UiAlign) = when (alignment) {
            UiAlign.CENTER -> change / 2f
            UiAlign.END -> change
            else -> 0f
        }
        val adjusted = rect.copy(
            x = rect.x - shift(width - rect.width, style.alignHorizontal),
            y = rect.y - shift(height - rect.height, style.alignVertical),
            width = width, height = height,
        )
        val placement = if (anchor != null) {
            UiLayoutAnchor(target?.node?.inputId, anchor.targetPoint, anchor.selfPoint, anchor.inheritPosition,
                anchor.inheritRotation, anchor.inheritScale).resolve(item.copy(rect = adjusted), parent, target, false)
        } else UiAnchorPlacement(UiMatrix4.translation(adjusted.x - parent.rect.x, adjusted.y - parent.rect.y, 0f))
        val after = style.placedTransform(adjusted, parent.rect, parent.worldTransform, placement)
        val x = if (handle.horizontal < 0) 1f else 0f
        val y = if (handle.vertical < 0) 1f else 0f
        return placement.offsetDelta(parent.worldTransform,
            item.worldTransform.project(x * rect.width, y * rect.height) ?: return null,
            after.project(x * width, y * height) ?: return null)
    }

    fun compensation(node: SceneObject, next: ComponentConfig, image: EditorSurfaceFrame): UiVec3? {
        val rect = item.rect
        val placement = if (next.isType<UiAnchor>()) {
            val ref = next.refAddress("target")
            val dest = if (ref == null) parent else node.resolveAddress(ref)?.let { image.layouts[it.address] }
            UiLayoutAnchor(dest?.node?.inputId, next[UiAnchor::targetPoint], next[UiAnchor::selfPoint],
                next[UiAnchor::inheritPosition], next[UiAnchor::inheritRotation], next[UiAnchor::inheritScale]).resolve(item, parent, dest, false)
        } else item.anchor ?: UiAnchorPlacement(UiMatrix4.translation(rect.x - parent.rect.x, rect.y - parent.rect.y, 0f))
        val adjusted = if (next.isType<UiPivot>()) {
            val pivot = SceneStyleModifiers.read(next, UiProps.Pivot) ?: return null
            style.with(UiStylePatch().apply { this[UiProps.Pivot] = pivot })
        } else style
        val matrix = adjusted.placedTransform(rect, parent.rect, parent.worldTransform, placement)
        val point = if (next.isType<UiAnchor>()) next[UiAnchor::selfPoint] else AnchorPoint()
        val x = point.x * rect.width
        val y = point.y * rect.height
        return placement.offsetDelta(parent.worldTransform,
            item.worldTransform.project(x, y) ?: return null, matrix.project(x, y) ?: return null)
    }
}

/** Capture the same additive channels the timeline inspector exposes, once per press. */
internal class SurfacePose(private val state: SceneEditorState, private val node: SceneObject) {
    private val start = TrsTransformF().set(node.localTransform)
    private val session = state.animations.session?.takeUnless { state.animations.document?.readOnly == true }
    private val address = session?.addressFor(PrefabOpEditor.relativePath(state.root, node), node.name)
    private val held = address?.let { session?.bonePose(it) }
    private val animated = NodeTrackProperty.entries.filter {
        address != null && session != null && (session.isRecording || session.isBoneAnimated(address, it) ||
            session.hasHeldBone(address))
    }

    fun move(dx: Float, dy: Float) {
        val delta = Vec3f(dx, dy, 0f)
        write(NodeTrackProperty.POSITION, (held?.position ?: Vec3f.ZERO) + delta,
            TrsTransformF().setCompositionOf(start.translation + delta, start.rotation, start.scale))
    }

    fun rotate(degrees: Float) {
        val turn = eulerRotationXyz(Vec3f(0f, 0f, degrees))
        write(NodeTrackProperty.ROTATION, ((held?.rotation ?: QuatF.IDENTITY) * turn).eulerDegreesXyz(),
            TrsTransformF().setCompositionOf(start.translation, start.rotation * turn, start.scale))
    }

    fun scale(factor: Float) {
        fun scaled(v: Vec3f) = Vec3f(v.x * factor, v.y * factor, v.z)
        write(NodeTrackProperty.SCALE, scaled(held?.scale ?: Vec3f.ONES),
            TrsTransformF().setCompositionOf(start.translation, start.rotation, scaled(start.scale)))
    }

    private fun write(property: NodeTrackProperty, value: Vec3f, pose: TrsTransformF) {
        if (property in animated && session != null && address != null) {
            session.editBone(address, property, value)
            return
        }
        val valid = pose.copyValidatedPoseTo(TrsTransformF()) ?: return
        state.prefabDocument.edit(SceneEdit.Pose(node.address, node.editPoseData(),
            SceneTransformSerializer.writePose(valid)), "pose:${node.address}")
    }
}
