package ru.hollowhorizon.hollowengine.client.ui.widgets

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Vector3f
import org.joml.Vector4f
import ru.hollowhorizon.hollowengine.client.editor.GizmoProjector
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.render.DebugLines
import ru.hollowhorizon.hollowengine.client.render.DebugShapes
import ru.hollowhorizon.hollowengine.client.render.SkeletonLayout
import ru.hollowhorizon.hollowengine.client.ui.SpringZoom
import ru.hollowhorizon.hollowengine.client.ui.UiCanvasDrawScope
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.vfx.VfxEffect
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.calculateBounds
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.*
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.tan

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
    initialAxesFrame: QuatF = QuatF.IDENTITY,
) : OrbitCamera {
    override var yaw by mutableStateOf(initialYaw)
    override var pitch by mutableStateOf(initialPitch)
    override val pitchLimit: Float get() = PITCH_LIMIT
    override var axesFrame: QuatF = initialAxesFrame

    private val zoomSpring = SpringZoom(initialDistance, MIN_DISTANCE, MAX_DISTANCE, perNotch = ZOOM_PER_NOTCH)
    val distance: Float get() = zoomSpring.value

    var targetX by mutableStateOf(0f)
    var targetY by mutableStateOf(initialTargetY)
    var targetZ by mutableStateOf(0f)

    var showFloor by mutableStateOf(true)
    var showWireframe by mutableStateOf(false)
    var showBoundingBox by mutableStateOf(false)
    var showSkeleton by mutableStateOf(false)
    var showColliders by mutableStateOf(false)
    var showComponentGizmos by mutableStateOf(true)
    var autoRotate by mutableStateOf(false)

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

    /** Logical viewport size in panel pixels, updated when laid out or drawn. */
    var viewportWidth by mutableStateOf(0f)
    var viewportHeight by mutableStateOf(0f)

    private var dragYaw = 0f
    private var dragPitch = 0f
    private val dragTarget = Vector3f()

    private val renderer = SceneViewportRenderer()

    override val selectionCenter: Vec3f? get() = selection()

    /** Frames [root] by centering on its bounds and snapping camera distance to fill [share] vertically. */
    fun frameBounds(root: SceneObject, share: Float = DEFAULT_FRAME_SHARE): Boolean {
        val bounds = root.calculateBounds() ?: return false
        focus(bounds.center)
        val span = bounds.span.coerceAtLeast(MIN_FRAME_SPAN)
        val halfFov = tan(FIELD_OF_VIEW * 0.5f)
        val idealDistance = (span * 0.5f) / (share.coerceAtLeast(0.1f) * halfFov)
        zoomSpring.snapTo(idealDistance.coerceIn(MIN_DISTANCE, MAX_DISTANCE))
        return true
    }

    /** Captures the camera state at pointer drag start; subsequent drags use total pointer displacement. */
    fun beginCameraDrag() {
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
        val scale = distance * PAN_SPEED
        targetX = dragTarget.x + (-basis.right.x * totalX + basis.up.x * totalY) * scale
        targetY = dragTarget.y + (-basis.right.y * totalX + basis.up.y * totalY) * scale
        targetZ = dragTarget.z + (-basis.right.z * totalX + basis.up.z * totalY) * scale
    }

    /** Applies one mouse-wheel zoom notch through the smooth zoom spring. */
    fun zoom(scrollY: Float) = zoomSpring.scroll(scrollY)

    /** Advances zoom spring and optional turntable auto-rotation for [frameNanos]. */
    fun advanceCamera(frameNanos: Long) {
        zoomSpring.advance(frameNanos)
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
        projector.axesFrame = axesFrame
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

    /** Renders [root] and optional timeline-driven [activeVfxEffect] into the offscreen target and blits it. */
    fun drawScene(scope: UiCanvasDrawScope, root: SceneObject?, activeVfxEffect: VfxEffect? = null) {
        if (root == null && activeVfxEffect == null) return
        scope.drawGl {
            if (rect.width > 1f && rect.height > 1f) {
                viewportWidth = rect.width
                viewportHeight = rect.height
                renderer.render(this@SceneViewportState, root, activeVfxEffect, rect, poseStack)
            }
        }
        scope.drawTexture(scope.bounds, { renderer.texture }, flipY = true, opaque = true, radius = scope.cornerRadius)
    }

    /** Releases the offscreen GPU render target held by this viewport. */
    fun close() {
        renderer.close()
    }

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
        const val PAN_SPEED = 0.0025f
        const val MIN_DISTANCE = 0.3f
        const val MAX_DISTANCE = 60f
        const val ZOOM_PER_NOTCH = 1.1f
        const val AUTO_ROTATE_DEGREES_PER_SEC = 20f

        const val DEFAULT_FRAME_SHARE = 0.72f
        const val MIN_FRAME_SPAN = 0.5f
        const val PICK_RADIUS = 7f
    }
}
