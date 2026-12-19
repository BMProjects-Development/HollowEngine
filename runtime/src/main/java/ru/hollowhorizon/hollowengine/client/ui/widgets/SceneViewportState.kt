package ru.hollowhorizon.hollowengine.client.ui.widgets

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f
import org.joml.Vector4f
import ru.hollowhorizon.hollowengine.client.editor.GizmoProjector
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.render.DebugLines
import ru.hollowhorizon.hollowengine.client.render.DebugShapes
import ru.hollowhorizon.hollowengine.client.render.SkeletonLayout
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.SceneWorldPreview
import ru.hollowhorizon.hollowengine.client.ui.UiCanvasDrawScope
import ru.hollowhorizon.hollowengine.client.ui.UiTextureAlpha
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSceneView
import ru.hollowhorizon.hollowengine.client.ui.scene.ClientUiSceneView
import ru.hollowhorizon.hollowengine.common.scene.calculateBounds
import ru.hollowhorizon.hollowengine.common.scene.LocalSceneScope
import ru.hollowhorizon.hollowengine.common.scene.spatialScope
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.*
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.tan

/** Inverse of the camera's local translation and XYZ rotation in degrees. */
internal fun UiSceneView.viewMatrix(): Matrix4f {
    val eye = cameraPosition
    val rotation = eulerRotationXyz(cameraRotation)
    return Matrix4f().rotation(Quaternionf(rotation.x, rotation.y, rotation.z, rotation.w).conjugate())
        .translate(-eye.x, -eye.y, -eye.z)
}

/** The vertical field of view of a 3D scene viewport camera, in degrees. */
internal const val SceneViewportFieldOfView = 50f

/**
 * Shared 3D viewport state for offscreen scene, VFX, model, and montage previews: owns the
 * perspective orbit camera, zoom spring, display toggles, debug overlay hooks, and offscreen
 * [SceneViewportRenderer].
 */
@Stable
class SceneViewportState(
    initialDistance: Float = 4.5f,
    initialYaw: Float = 35f,
    initialPitch: Float = 22f,
    initialTargetY: Float = 0.7f,
) : OrbitCamera {
    var viewRevision by mutableIntStateOf(0)
        private set

    private var yawValue by mutableStateOf(initialYaw)
    private var pitchValue by mutableStateOf(initialPitch)
    override var yaw: Float
        get() = yawValue
        set(value) {
            if (yawValue == value) return
            yawValue = value
            viewRevision++
        }
    override var pitch: Float
        get() = pitchValue
        set(value) {
            if (pitchValue == value) return
            pitchValue = value
            viewRevision++
        }
    override val pitchLimit: Float get() = PITCH_LIMIT

    private val zoomSpring = SceneOrbitZoom(initialDistance, FAR)
    val distance: Float get() = zoomSpring.distance

    private var targetXValue by mutableStateOf(0f)
    private var targetYValue by mutableStateOf(initialTargetY)
    private var targetZValue by mutableStateOf(0f)
    var targetX: Float
        get() = targetXValue
        set(value) {
            if (targetXValue == value) return
            targetXValue = value
            viewRevision++
        }
    var targetY: Float
        get() = targetYValue
        set(value) {
            if (targetYValue == value) return
            targetYValue = value
            viewRevision++
        }
    var targetZ: Float
        get() = targetZValue
        set(value) {
            if (targetZValue == value) return
            targetZValue = value
            viewRevision++
        }

    internal var hasPreviewFloor by mutableStateOf(true)
    private var showFloorValue by mutableStateOf(true)
    private var showWireframeValue by mutableStateOf(false)
    private var showBoundingBoxValue by mutableStateOf(false)
    private var showSkeletonValue by mutableStateOf(false)
    private var showCollidersValue by mutableStateOf(false)
    private var showComponentGizmosValue by mutableStateOf(true)
    private var autoRotateValue by mutableStateOf(false)

    var showFloor: Boolean
        get() = hasPreviewFloor && showFloorValue
        set(value) {
            if (showFloorValue == value) return
            showFloorValue = value
            viewRevision++
        }
    var showWireframe: Boolean
        get() = showWireframeValue
        set(value) {
            if (showWireframeValue == value) return
            showWireframeValue = value
            viewRevision++
        }
    var showBoundingBox: Boolean
        get() = showBoundingBoxValue
        set(value) {
            if (showBoundingBoxValue == value) return
            showBoundingBoxValue = value
            viewRevision++
        }
    var showSkeleton: Boolean
        get() = showSkeletonValue
        set(value) {
            if (showSkeletonValue == value) return
            showSkeletonValue = value
            viewRevision++
        }
    var showColliders: Boolean
        get() = showCollidersValue
        set(value) {
            if (showCollidersValue == value) return
            showCollidersValue = value
            viewRevision++
        }
    var showComponentGizmos: Boolean
        get() = showComponentGizmosValue
        set(value) {
            if (showComponentGizmosValue == value) return
            showComponentGizmosValue = value
            viewRevision++
        }
    var autoRotate: Boolean
        get() = autoRotateValue
        set(value) {
            if (autoRotateValue == value) return
            autoRotateValue = value
            viewRevision++
        }

    var selectedNode: () -> SceneObject? = { null }
    var selectedComponentId: () -> UUID? = { null }
    var selection: () -> Vec3f? = { null }

    /** Which decals also show their projection overlay, keyed by `bone/id`. */
    var decalOverlay: ((String) -> Boolean)? = null

    /** Optional depth-tested line batch hook (e.g. custom grids/guides under geometry). */
    var debugBackdrop: ((DebugLines.Batch) -> Unit)? = null

    /** Optional solid debug fill hook rendered over the scene. */
    var debugFill: ((DebugShapes.Batch) -> Unit)? = null

    /** Optional overlay line batch hook rendered over the scene. */
    var debugDraw: ((DebugLines.Batch) -> Unit)? = null

    /** Whether attached sound components audition while playing in this viewport. */
    var playsSounds: Boolean = false

    /** Optional timeline clock in seconds for scene-bound VFX playback. */
    var effectClock: (() -> Float)? = null

    /** Optional emission gate predicate `(owner, bindingId, seconds)` for timeline-driven effects. */
    var effectEmitting: ((owner: SceneObject, bindingId: UUID, seconds: Float) -> Boolean)? = null

    private var viewportWidthValue by mutableStateOf(0f)
    private var viewportHeightValue by mutableStateOf(0f)

    /** Logical viewport size in panel pixels, updated when laid out or drawn. */
    var viewportWidth: Float
        get() = viewportWidthValue
        set(value) {
            if (viewportWidthValue == value) return
            viewportWidthValue = value
            viewRevision++
        }
    var viewportHeight: Float
        get() = viewportHeightValue
        set(value) {
            if (viewportHeightValue == value) return
            viewportHeightValue = value
            viewRevision++
        }

    private var dragYaw = 0f
    private var dragPitch = 0f
    private val dragTarget = Vector3f()
    private var dragScale = 0f

    // The UI builder swaps the holder on disposal. Only the render thread uses its GPU resources.
    @Volatile
    private var renderer = lazy(::SceneViewportRenderer)

    override val selectionCenter: Vec3f? get() = selection()

    internal data class Viewpoint(val yaw: Float, val pitch: Float, val target: Vec3f, val distance: Float)

    internal fun viewpoint() = Viewpoint(yaw, pitch, Vec3f(targetX, targetY, targetZ), distance)

    internal fun restore(view: Viewpoint) {
        yaw = view.yaw
        pitch = view.pitch
        focus(view.target)
        snapDistance(view.distance)
    }

    private fun snapDistance(value: Float) {
        val before = distance
        zoomSpring.snapTo(value)
        if (distance != before) viewRevision++
    }

    /** Frames [root] by centering on its bounds and snapping camera distance to fill [share] vertically. */
    fun frameBounds(root: SceneObject, share: Float = DEFAULT_FRAME_SHARE): Boolean =
        frameBounds(root, share, world = false)

    internal fun frameBounds(root: SceneObject, share: Float = DEFAULT_FRAME_SHARE, world: Boolean): Boolean {
        val bounds = root.calculateBounds(root.childScope as? LocalSceneScope ?: root.spatialScope) ?: return false
        focus(bounds.center)
        val span = bounds.span.coerceAtLeast(MIN_FRAME_SPAN)
        val halfFov = tan(FIELD_OF_VIEW * 0.5f)
        val idealDistance = (span * 0.5f) / (share.coerceAtLeast(0.1f) * halfFov)
        snapDistance(if (world) idealDistance else idealDistance.coerceAtMost(SceneOrbitZoom.MODEL_LIMIT))
        return true
    }

    /** Captures the camera state at pointer drag start; subsequent drags use total pointer displacement. */
    fun beginCameraDrag() = beginCameraDrag(viewportHeight, distance)

    internal fun beginCameraDrag(height: Float, depth: Float) {
        snapDistance(distance)
        dragScale = depth * unitsPerPixel(height)
        dragYaw = yaw
        dragPitch = pitch
        dragTarget.set(targetX, targetY, targetZ)
    }

    /** Orbits the camera relative to the orientation captured in [beginCameraDrag]. */
    fun orbit(totalX: Float, totalY: Float) = orbitTo(
        (dragYaw - totalX * ORBIT_SPEED) % 360f,
        (dragPitch + totalY * ORBIT_SPEED).coerceIn(-PITCH_LIMIT, PITCH_LIMIT)
    )

    /** Pans the orbit pivot along the screen plane relative to [beginCameraDrag]. */
    fun pan(totalX: Float, totalY: Float) {
        val basis = cameraBasis()
        val scale = dragScale
        targetX = dragTarget.x + (-basis.right.x * totalX + basis.up.x * totalY) * scale
        targetY = dragTarget.y + (-basis.right.y * totalX + basis.up.y * totalY) * scale
        targetZ = dragTarget.z + (-basis.right.z * totalX + basis.up.z * totalY) * scale
    }

    internal fun unitsPerPixel(height: Float) = 2f * tan(FIELD_OF_VIEW * 0.5f) / height.coerceAtLeast(1f)

    fun zoom(scrollY: Float) = zoomSpring.scroll(scrollY)

    internal fun zoomWorld(scrollY: Float, cursor: OrbitPointer) {
        if (scrollY == 0f || !scrollY.isFinite()) return
        if (!zoomSpring.moving) cursor.depth?.let { depth ->
            val before = distance
            val forward = cameraBasis().forward
            snapDistance(depth)
            targetX += forward.x * (distance - before)
            targetY += forward.y * (distance - before)
            targetZ += forward.z * (distance - before)
        }
        zoomSpring.scroll(scrollY, cursor)
    }

    fun advanceCamera(frameNanos: Long) {
        val before = distance
        zoomSpring.advance(frameNanos, this)
        if (distance != before) viewRevision++
    }

    internal fun tickAutoRotate() {
        if (autoRotate) yaw = (yaw + AUTO_ROTATE_DEGREES_PER_SEC * TickHandler.deltaFrameTime) % 360f
    }

    override fun turnTo(yaw: Float, pitch: Float, around: Vec3f?) {
        val before = around?.let { cameraBasis() }
        this.yaw = yaw
        this.pitch = pitch
        if (around == null || before == null) return
        val after = cameraBasis()
        val offset = Vector3f(targetX - around.x, targetY - around.y, targetZ - around.z)
        val turned =
            Vector3f(after.right).mul(offset.dot(before.right)).add(Vector3f(after.up).mul(offset.dot(before.up)))
                .add(Vector3f(after.forward).mul(offset.dot(before.forward)))
        targetX = around.x + turned.x
        targetY = around.y + turned.y
        targetZ = around.z + turned.z
    }

    override fun focus(point: Vec3f) {
        snapDistance(distance)
        targetX = point.x
        targetY = point.y
        targetZ = point.z
    }

    /** Camera basis vectors in scene space. */
    class Basis(val eye: Vector3f, val right: Vector3f, val up: Vector3f, val forward: Vector3f)

    override fun toView(world: Vec3f): Vec3f {
        val basis = cameraBasis()
        val direction = Vector3f(world.x, world.y, world.z)
        return Vec3f(direction.dot(basis.right), direction.dot(basis.up), -direction.dot(basis.forward))
    }

    override fun anglesFor(back: Vec3f): Pair<Float, Float> = anglesAround(back, yawSign = 1f, yawOffset = 0f)

    /** Computes the eye position and orthonormal camera axes in scene space. */
    fun cameraBasis(): Basis {
        val yawRad = Math.toRadians(yaw.toDouble()).toFloat()
        val pitchRad = Math.toRadians(pitch.toDouble()).toFloat()
        val back = Vector3f(cos(pitchRad) * sin(yawRad), sin(pitchRad), cos(pitchRad) * cos(yawRad))
        val eye = Vector3f(targetX, targetY, targetZ).add(Vector3f(back).mul(distance))
        val forward = Vector3f(back).negate()
        val right = Vector3f(forward).cross(Vector3f(0f, 1f, 0f)).normalize()
        val up = Vector3f(right).cross(forward).normalize()
        return Basis(eye, right, up, forward)
    }

    /** Builds the look-at view matrix, optionally rotated by camera shake degrees `[pitch, yaw, roll]`. */
    fun viewMatrix(shake: FloatArray? = null): Matrix4f {
        val basis = cameraBasis()
        val look = Matrix4f().setLookAt(
            basis.eye.x, basis.eye.y, basis.eye.z,
            targetX, targetY, targetZ,
            0f, 1f, 0f,
        )
        if (shake == null) return look
        return Matrix4f().rotateZ(Math.toRadians(shake[2].toDouble()).toFloat())
            .rotateX(Math.toRadians(shake[0].toDouble()).toFloat())
            .rotateY(Math.toRadians(shake[1].toDouble()).toFloat()).mul(look)
    }

    /** Builds the perspective projection matrix for a viewport of ([width], [height]). */
    fun perspective(width: Float, height: Float): Matrix4f =
        Matrix4f().setPerspective(FIELD_OF_VIEW, (width / height.coerceAtLeast(1f)).coerceAtLeast(0.01f), NEAR, FAR)

    internal fun perspective(width: Float, height: Float, degrees: Float): Matrix4f {
        val safeFov = if (degrees.isFinite()) degrees.coerceIn(1f, 179f) else SceneViewportFieldOfView
        return Matrix4f().setPerspective(Math.toRadians(safeFov.toDouble()).toFloat(), width / height, NEAR, FAR)
    }

    private fun pixels(rect: UiRect): Matrix4f {
        val halfWidth = rect.width / 2f
        val halfHeight = rect.height / 2f
        return Matrix4f(
            halfWidth, 0f, 0f, 0f,
            0f, -halfHeight, 0f, 0f,
            0f, 0f, -PANEL_DEPTH, 0f,
            rect.x + halfWidth, rect.y + halfHeight, 0f, 1f,
        )
    }

    /** Combined scene-space to logical-pixel transform before perspective division. */
    fun panelMatrix(width: Float, height: Float): Matrix4f =
        pixels(UiRect(0f, 0f, width, height)).mul(perspective(width, height)).mul(viewMatrix())

    /** Projects a scene-space point using [matrix], returning null if behind the near plane. */
    fun project(matrix: Matrix4f, point: Vector3f): Vector3f? {
        val clip = matrix.transform(Vector4f(point, 1f))
        if (clip.w <= NEAR) return null
        return Vector3f(clip.x / clip.w, clip.y / clip.w, clip.w)
    }

    /** Captures this viewport's camera into [projector] for unified 3D gizmo projection and picking. */
    fun captureProjector(projector: GizmoProjector) {
        val width = viewportWidth
        val height = viewportHeight
        if (width <= 1f || height <= 1f) return
        val eye = cameraBasis().eye
        projector.capture(
            view = viewMatrix().setTranslation(0f, 0f, 0f),
            projection = perspective(width, height),
            cameraPosition = Vec3(eye.x.toDouble(), eye.y.toDouble(), eye.z.toDouble()),
            fovDegrees = SceneViewportFieldOfView,
            width = width,
            height = height,
        )
    }

    /** Returns the bones under panel coordinates ([x], [y]), nearest first. */
    fun bonesAt(root: SceneObject, x: Float, y: Float, radius: Float = PICK_RADIUS): List<SceneObject> {
        if (viewportWidth <= 1f || viewportHeight <= 1f || root.isRemoved) return emptyList()
        val matrix = panelMatrix(viewportWidth, viewportHeight)
        return SkeletonLayout.of(root).mapNotNull { bone ->
            val head = project(matrix, Vector3f(bone.head.x, bone.head.y, bone.head.z)) ?: return@mapNotNull null
            val tail = project(matrix, Vector3f(bone.tail.x, bone.tail.y, bone.tail.z)) ?: return@mapNotNull null
            val distance = distanceToSegment(x, y, head.x, head.y, tail.x, tail.y)
            if (distance <= radius) bone.node to distance else null
        }.sortedBy { it.second }.map { it.first }
    }

    /** Renders [root] into the offscreen target and blits it. */
    fun drawScene(scope: UiCanvasDrawScope, root: SceneObject?, externalVfxUpdate: Boolean = false) {
        if (root != null) drawScene(scope, externalVfxUpdate) { root }
    }

    internal fun drawScene(
        scope: UiCanvasDrawScope,
        externalVfxUpdate: Boolean = false,
        local: UiSceneView? = null,
        world: SceneWorldPreview? = null,
        guides: Boolean = true,
        renderBounds: UiRect = scope.bounds,
        destination: UiRect = scope.bounds,
        root: () -> SceneObject?,
    ) {
        val renderer = renderer.value
        scope.drawGl(renderBounds) {
            if (rect.width > 1f && rect.height > 1f) {
                viewportWidth = destination.width
                viewportHeight = destination.height
                val target = root()
                val view = target?.childScope as? ClientUiSceneView
                val draw = { renderer.render(this@SceneViewportState, target, externalVfxUpdate, rect, poseStack, local, world, guides) }
                if (view == null) draw() else view.render(draw)
            }
        }
        val alpha = if (local?.transparent == true) UiTextureAlpha.PREMULTIPLIED else UiTextureAlpha.OPAQUE
        val radius = if (destination == scope.bounds) scope.cornerRadius else 0f
        scope.drawTexture(destination, { renderer.texture }, alpha, flipY = true, radius = radius)
    }

    /** Capture only the current target. A later draw may already belong to a reopened tab. */
    internal fun detachRenderer(): AutoCloseable {
        val previous = renderer
        renderer = lazy(::SceneViewportRenderer)
        return AutoCloseable { if (previous.isInitialized()) previous.value.close() }
    }

    internal fun retireRenderer() {
        val previous = detachRenderer()
        RenderSystem.recordRenderCall { previous.close() }
    }

    fun close() = detachRenderer().close()

    private fun distanceToSegment(x: Float, y: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val lengthSquared = dx * dx + dy * dy
        if (lengthSquared < 1.0e-6f) return hypot(ax - x, ay - y)
        val along = (((x - ax) * dx + (y - ay) * dy) / lengthSquared).coerceIn(0f, 1f)
        return hypot(ax + dx * along - x, ay + dy * along - y)
    }

    private companion object {
        const val PITCH_LIMIT = 89f
        val FIELD_OF_VIEW = Math.toRadians(SceneViewportFieldOfView.toDouble()).toFloat()
        const val NEAR = 0.05f
        const val FAR = 1024f
        const val PANEL_DEPTH = 500f

        const val ORBIT_SPEED = 0.35f
        const val AUTO_ROTATE_DEGREES_PER_SEC = 20f

        const val DEFAULT_FRAME_SHARE = 0.72f
        const val MIN_FRAME_SPAN = 0.5f
        const val PICK_RADIUS = 7f
    }
}
