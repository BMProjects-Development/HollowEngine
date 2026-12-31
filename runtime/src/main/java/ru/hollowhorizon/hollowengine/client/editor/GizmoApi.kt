package ru.hollowhorizon.hollowengine.client.editor

import net.minecraft.world.phys.Vec3
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.*
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.*

/** Screen-space readout label shown next to an active gizmo handle or target. */
data class GizmoReadout(val x: Float, val y: Float, val text: String)

/** Formats a numeric gizmo delta or magnitude cleanly across world and preview overlays. */
fun formatGizmoNumber(value: Double): String {
    val absValue = abs(value)
    val precision = when {
        absValue >= 1000.0 -> 0
        absValue >= 100.0 -> 1
        absValue >= 1.0 -> 2
        absValue >= 0.01 -> 3
        else -> 4
    }
    return "%.${precision}f".format(Locale.ROOT, value)
}

/** Non-interactive projected 2D guide line drawn alongside gizmo handles. */
data class GizmoGuide(
    val points: List<Pt>,
    val color: Color,
    val width: Float = 1.4f,
    val closed: Boolean = false,
)

/** Stateful drag interaction for a custom gizmo handle inside [GizmoSession]. */
interface CustomGizmoDrag {
    val handleId: String

    /** Advances this drag to panel/screen position ([x], [y]) under [modifiers]; returns true if handled. */
    fun update(projector: GizmoProjector, snapping: GizmoSnapping, x: Float, y: Float, modifiers: Int): Boolean

    /** Optional screen-space numeric label displayed while dragging. */
    fun readout(projector: GizmoProjector): GizmoReadout?

    /** Commits the drag gesture when released. */
    fun end()

    /** Reverts any tentative edits and ends the drag gesture. */
    fun cancel()
}

/**
 * Interactive custom handle emitted by a [GizmoTool] or [ComponentGizmoProvider] into screen space.
 */
class CustomGizmoHandle(
    val id: String,
    val renderLines: List<GizmoStroke>,
    val fillPolygon: List<Pt>?,
    val color: Color,
    val width: Float,
    val depth: Float,
    val pick: PickPrimitive,
    val emphasis: Float = 1f,
    val beginDrag: (projector: GizmoProjector, x: Float, y: Float) -> CustomGizmoDrag?,
)

/** Combined custom guides and handles produced for one frame of a [GizmoSession]. */
class CustomGizmoFrame(
    val guides: List<GizmoGuide>,
    val handles: List<CustomGizmoHandle>,
) {
    companion object {
        val EMPTY = CustomGizmoFrame(emptyList(), emptyList())
    }
}

/**
 * Immediate-mode 3D-to-2D builder used by [GizmoTool]s and [ComponentGizmoProvider]s to emit
 * near-clipped wireframe guides and interactive handles sharing [GizmoSession]'s projection and snapping.
 */
class GizmoBuilder(
    val projector: GizmoProjector,
    val snapping: GizmoSnapping,
) {
    private val guides = ArrayList<GizmoGuide>()
    private val handles = ArrayList<CustomGizmoHandle>()
    private val forwardAxis: Vec3? = projector.viewAxes()?.third?.scale(-1.0)
    private val cameraPos: Vec3 = projector.cameraPosition

    /** Projects and emits a single 3D segment from [a] to [b]. */
    fun segment(a: Vec3, b: Vec3, color: Color, width: Float = 1.4f) {
        val (start, end) = clipToNear(a, b) ?: return
        val from = projector.project(start)
        val to = projector.project(end)
        if (!from.onScreen || !to.onScreen) return
        if (!withinLimit(from.x, from.y) || !withinLimit(to.x, to.y)) return
        guides += GizmoGuide(listOf(Pt(from.x, from.y), Pt(to.x, to.y)), color, width)
    }

    /** Convenience overload accepting `Vec3f` endpoints. */
    fun segment(a: Vec3f, b: Vec3f, color: Color, width: Float = 1.4f) = segment(
        Vec3(a.x.toDouble(), a.y.toDouble(), a.z.toDouble()),
        Vec3(b.x.toDouble(), b.y.toDouble(), b.z.toDouble()),
        color,
        width
    )

    /** Projects and emits a 3D polyline as continuous screen-space chains, optionally closing the loop. */
    fun polyline(points: List<Vec3>, color: Color, width: Float = 1.4f, closed: Boolean = false) {
        if (points.size < 2) return
        val count = if (closed && points.size > 2) points.size else points.size - 1
        var chain = ArrayList<Pt>(count + 1)
        var allConnected = true

        fun flush() {
            if (chain.size >= 2) guides += GizmoGuide(chain, color, width, closed = false)
            chain = ArrayList()
        }

        for (i in 0 until count) {
            val a = points[i]
            val b = points[(i + 1) % points.size]
            val clipped = clipToNear(a, b)
            if (clipped == null) {
                allConnected = false
                flush()
                continue
            }
            val from = projector.project(clipped.first)
            val to = projector.project(clipped.second)
            if (!from.onScreen || !to.onScreen || !withinLimit(from.x, from.y) || !withinLimit(to.x, to.y)) {
                allConnected = false
                flush()
                continue
            }
            val startPt = Pt(from.x, from.y)
            val endPt = Pt(to.x, to.y)
            val tail = chain.lastOrNull()
            if (tail != null && abs(tail.x - startPt.x) <= 0.05f && abs(tail.y - startPt.y) <= 0.05f) {
                chain += endPt
            } else {
                if (tail != null) {
                    allConnected = false
                    flush()
                }
                chain += startPt
                chain += endPt
            }
        }
        if (closed && allConnected && chain.size >= 3) {
            val first = chain.first()
            val last = chain.last()
            if (abs(first.x - last.x) <= 0.05f && abs(first.y - last.y) <= 0.05f) {
                chain.removeAt(chain.lastIndex)
            }
            if (chain.size >= 3) {
                guides += GizmoGuide(chain, color, width, closed = true)
                return
            }
        }
        flush()
    }

    /** Emits a wireframe circle centered at [center] spanning orthonormal plane vectors [axisU] and [axisV]. */
    fun circle(
        center: Vec3,
        axisU: Vec3,
        axisV: Vec3,
        radius: Double,
        color: Color,
        segments: Int = DEFAULT_CIRCLE_SEGMENTS,
        width: Float = 1.4f,
    ) {
        if (segments < 3 || !radius.isFinite()) return
        val points = ArrayList<Vec3>(segments)
        val step = (2.0 * PI) / segments
        for (i in 0 until segments) {
            val angle = i * step
            val cu = cos(angle) * radius
            val sv = sin(angle) * radius
            points += Vec3(
                center.x + axisU.x * cu + axisV.x * sv,
                center.y + axisU.y * cu + axisV.y * sv,
                center.z + axisU.z * cu + axisV.z * sv,
            )
        }
        polyline(points, color, width, closed = true)
    }

    /** Emits a wireframe box spanning `[-halfExtents, +halfExtents]` in [matrix] space. */
    fun box(matrix: Mat4f, halfExtents: Vec3f, color: Color, width: Float = 1.4f) {
        val corners = Array(8) { index ->
            val sx = if (index and 1 == 0) -halfExtents.x else halfExtents.x
            val sy = if (index and 2 == 0) -halfExtents.y else halfExtents.y
            val sz = if (index and 4 == 0) -halfExtents.z else halfExtents.z
            val p = matrix.transform(Vec3f(sx, sy, sz), 1f, MutableVec3f())
            Vec3(p.x.toDouble(), p.y.toDouble(), p.z.toDouble())
        }
        for (index in 0 until 8) {
            for (bit in BOX_BITS) {
                if (index and bit == 0) segment(corners[index], corners[index or bit], color, width)
            }
        }
    }

    /**
     * Emits a draggable linear handle anchored at world [origin] moving along world [axis].
     * The magnitude of [axis] defines 1.0 unit in the handle's metric, preserving 1:1 cursor tracking
     * across arbitrarily scaled scene transforms and supporting Shift-fine and Ctrl/Alt-snap modifiers.
     */
    fun axisHandle(
        id: String,
        origin: Vec3,
        axis: Vec3,
        color: Color,
        knobRadiusPx: Float = DEFAULT_KNOB_RADIUS_PX,
        onBegin: () -> Unit = {},
        onDrag: (delta: Float) -> Unit,
        onCancel: () -> Unit = {},
        onEnd: () -> Unit = {},
        readout: (delta: Float) -> String = { formatGizmoNumber(it.toDouble()) },
    ) {
        val axisLength = axis.length()
        if (axisLength <= 1.0e-6) return
        val originScreen = projector.project(origin)
        if (!originScreen.onScreen || !withinLimit(originScreen.x, originScreen.y)) return

        val dir = axis.scale(1.0 / axisLength)
        val cx = originScreen.x
        val cy = originScreen.y
        val quad = listOf(
            Pt(cx - knobRadiusPx, cy - knobRadiusPx),
            Pt(cx + knobRadiusPx, cy - knobRadiusPx),
            Pt(cx + knobRadiusPx, cy + knobRadiusPx),
            Pt(cx - knobRadiusPx, cy + knobRadiusPx),
        )
        val pickRadius = max(knobRadiusPx + 3f, MIN_PICK_RADIUS_PX)

        handles += CustomGizmoHandle(
            id = id,
            renderLines = listOf(GizmoStroke(quad, closed = true)),
            fillPolygon = quad,
            color = color,
            width = 1.4f,
            depth = originScreen.depth,
            pick = PickPrimitive.Disc(Pt(cx, cy), pickRadius),
            beginDrag = { activeProjector, startX, startY ->
                val startRay = activeProjector.screenRay(startX, startY)
                val tipScreen = activeProjector.project(origin.add(axis))
                val sx = tipScreen.x - originScreen.x
                val sy = tipScreen.y - originScreen.y
                val screenLenSq = sx * sx + sy * sy
                val grazing = startRay == null || abs(startRay.direction.dot(dir)) > GRAZING_DOT_LIMIT
                val referenceParam = if (!grazing) {
                    closestParamOnAxis(startRay, origin, dir)
                } else null
                if (referenceParam == null && (!tipScreen.onScreen || screenLenSq <= 1.0e-4f)) {
                    null
                } else {
                    onBegin()
                    AxisDrag(
                        handleId = id,
                        origin = origin,
                        axis = axis,
                        unitDir = dir,
                        axisLength = axisLength,
                        startX = startX,
                        startY = startY,
                        screenAxisX = sx,
                        screenAxisY = sy,
                        screenAxisLenSq = screenLenSq,
                        referenceParam = referenceParam,
                        onDrag = onDrag,
                        onCancel = onCancel,
                        onEnd = onEnd,
                        readoutFormatter = readout,
                    )
                }
            },
        )
    }

    /** Appends a fully custom interactive handle. */
    fun customHandle(handle: CustomGizmoHandle) {
        handles += handle
    }

    /** Finalizes all accumulated guides and handles into a renderable/pickable frame. */
    fun build(): CustomGizmoFrame = CustomGizmoFrame(guides, handles)

    private fun clipToNear(a: Vec3, b: Vec3): Pair<Vec3, Vec3>? {
        val fwd = forwardAxis ?: return a to b
        val da = a.subtract(cameraPos).dot(fwd) - NEAR_CLIP
        val db = b.subtract(cameraPos).dot(fwd) - NEAR_CLIP
        if (da < 0.0 && db < 0.0) return null
        if (da >= 0.0 && db >= 0.0) return a to b
        val t = da / (da - db)
        val cut = Vec3(
            a.x + (b.x - a.x) * t,
            a.y + (b.y - a.y) * t,
            a.z + (b.z - a.z) * t,
        )
        return if (da < 0.0) cut to b else a to cut
    }

    private fun withinLimit(x: Float, y: Float): Boolean =
        x.isFinite() && y.isFinite() && x in -SCREEN_LIMIT..SCREEN_LIMIT && y in -SCREEN_LIMIT..SCREEN_LIMIT

    private class AxisDrag(
        override val handleId: String,
        private val origin: Vec3,
        private val axis: Vec3,
        private val unitDir: Vec3,
        private val axisLength: Double,
        private val startX: Float,
        private val startY: Float,
        private val screenAxisX: Float,
        private val screenAxisY: Float,
        private val screenAxisLenSq: Float,
        private val referenceParam: Double?,
        private val onDrag: (Float) -> Unit,
        private val onCancel: () -> Unit,
        private val onEnd: () -> Unit,
        private val readoutFormatter: (Float) -> String,
    ) : CustomGizmoDrag {
        private var lastDelta = 0f

        override fun update(
            projector: GizmoProjector,
            snapping: GizmoSnapping,
            x: Float,
            y: Float,
            modifiers: Int,
        ): Boolean {
            val speed = if (modifiers and GLFW.GLFW_MOD_SHIFT != 0) FINE_SPEED else 1.0
            val rawDelta = computeRawDelta(projector, x, y) ?: return false
            var delta = rawDelta * speed
            val step = GizmoStep.of(modifiers)
            if (step != null) {
                val tick = snapping.translation(step)
                if (tick > 0.0) delta = round(delta / tick) * tick
            }
            val next = delta.toFloat()
            lastDelta = next
            onDrag(next)
            return true
        }

        private fun computeRawDelta(projector: GizmoProjector, x: Float, y: Float): Double? {
            if (referenceParam != null) {
                val ray = projector.screenRay(x, y)
                val t = ray?.let { closestParamOnAxis(it, origin, unitDir) }
                if (t != null) return (t - referenceParam) / axisLength
            }
            if (screenAxisLenSq <= 1.0e-4f) return null
            val dx = x - startX
            val dy = y - startY
            return ((dx * screenAxisX + dy * screenAxisY) / screenAxisLenSq).toDouble()
        }

        override fun readout(projector: GizmoProjector): GizmoReadout? {
            val anchor = origin.add(axis.scale(lastDelta.toDouble()))
            val screen = projector.project(anchor)
            if (!screen.onScreen) return null
            return GizmoReadout(screen.x, screen.y, readoutFormatter(lastDelta))
        }

        override fun end() = onEnd()

        override fun cancel() {
            onCancel()
            onEnd()
        }
    }

    private companion object {
        const val DEFAULT_CIRCLE_SEGMENTS = 40
        const val DEFAULT_KNOB_RADIUS_PX = 4.5f
        const val MIN_PICK_RADIUS_PX = 7f
        const val NEAR_CLIP = 0.06
        const val SCREEN_LIMIT = 8000f
        const val FINE_SPEED = 0.1
        const val GRAZING_DOT_LIMIT = 0.985
        val BOX_BITS = intArrayOf(1, 2, 4)
    }
}

/** Custom interactive gizmo tool contributed directly to a [GizmoSession]. */
interface GizmoTool {
    val id: String
    fun build(gizmo: GizmoBuilder)
}

/** Context supplied to [ComponentGizmoProvider]s for the scene and selection under an active gizmo. */
interface SceneGizmoHost {
    val root: SceneObject
    val selectedNode: SceneObject?
    val selectedComponentId: UUID?
    val sceneToWorld: Mat4f get() = Mat4f.IDENTITY
    val showComponentHandles: Boolean get() = true

    /** The evaluated pose may live on a preview copy. Edits still target the authored node. */
    fun poseOf(node: SceneObject): SceneObject = node

    fun beginEdit()
    fun endEdit()
    fun restoreEdit(restore: () -> Unit) = restore()
    fun <T : Any> editComponent(node: SceneObject, componentId: UUID, next: T, mergeKey: String? = null)
}

/** Contributes 3D gizmo guides and interactive handles for components of type [T]. */
fun interface ComponentGizmoProvider<T : Any> {
    fun build(gizmo: GizmoBuilder, host: SceneGizmoHost, node: SceneObject, componentId: UUID, component: T)
}

/**
 * Shared registry of component-specific gizmo providers used uniformly across scene/prefab/VFX
 * editors, montage previews, and the in-world scene inspector.
 */
object ComponentGizmoRegistry {
    private class Entry<T : Any>(val type: Class<T>, val provider: ComponentGizmoProvider<T>) {
        @Suppress("UNCHECKED_CAST")
        fun tryBuild(
            gizmo: GizmoBuilder,
            host: SceneGizmoHost,
            node: SceneObject,
            id: UUID,
            component: Any,
        ) {
            if (type.isInstance(component)) {
                provider.build(gizmo, host, node, id, component as T)
            }
        }
    }

    private val entries = CopyOnWriteArrayList<Entry<*>>()

    @Volatile
    private var builtinsRegistered = false

    private fun ensureBuiltins() {
        if (builtinsRegistered) return
        synchronized(this) {
            if (builtinsRegistered) return
            builtinsRegistered = true
            register(VfxEmitterGizmoProvider)
            register(DecalGizmoProvider)
            register(ProjectorGizmoProvider)
            register(ColliderGizmoProvider)
        }
    }

    /** Registers [provider] for component class [type]; closing the handle unregisters it. */
    fun <T : Any> register(type: Class<T>, provider: ComponentGizmoProvider<T>): AutoCloseable {
        ensureBuiltins()
        val entry = Entry(type, provider)
        entries += entry
        return AutoCloseable { entries.remove(entry) }
    }

    /** Reified helper to register a [ComponentGizmoProvider] for component type [T]. */
    inline fun <reified T : Any> register(provider: ComponentGizmoProvider<T>): AutoCloseable =
        register(T::class.java, provider)

    /** Builds component gizmos for [host]'s current selection into [gizmo]. */
    fun build(gizmo: GizmoBuilder, host: SceneGizmoHost) {
        ensureBuiltins()
        val node = host.selectedNode ?: return
        if (node.isRemoved || node.scene.isClosed) return
        val selectedId = host.selectedComponentId
        if (selectedId != null) {
            val component = node.component(selectedId) ?: return
            for (entry in entries) entry.tryBuild(gizmo, host, node, selectedId, component)
            return
        }
        for ((id, component) in node.components) {
            for (entry in entries) entry.tryBuild(gizmo, host, node, id, component)
        }
    }
}
