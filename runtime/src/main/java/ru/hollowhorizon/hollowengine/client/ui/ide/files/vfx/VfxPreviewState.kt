package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.joml.Matrix4f
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.editor.GizmoProjector
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.ui.UiCanvasDrawScope
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.widgets.OrbitCamera
import ru.hollowhorizon.hollowengine.client.ui.widgets.SceneViewportState
import ru.hollowhorizon.hollowengine.client.vfx.VfxBudget
import ru.hollowhorizon.hollowengine.client.vfx.VfxEffect
import ru.hollowhorizon.hollowengine.client.vfx.VfxPlaneEnvironment
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffect
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.VfxProperty

/**
 * Timeline playback state and preview controller for one [VfxEffect], backed by the shared
 * [SceneViewportState] for camera, display toggles, and offscreen rendering.
 */
@Stable
class VfxPreviewState(
    val viewport: SceneViewportState = SceneViewportState(),
) : OrbitCamera by viewport {
    constructor(initialDistance: Float) : this(SceneViewportState(initialDistance = initialDistance))

    val distance: Float get() = viewport.distance
    var targetX: Float
        get() = viewport.targetX
        set(value) {
            viewport.targetX = value
        }
    var targetY: Float
        get() = viewport.targetY
        set(value) {
            viewport.targetY = value
        }
    var targetZ: Float
        get() = viewport.targetZ
        set(value) {
            viewport.targetZ = value
        }

    var showFloor: Boolean
        get() = viewport.showFloor
        set(value) {
            viewport.showFloor = value
        }
    var showShape: Boolean
        get() = viewport.showComponentGizmos
        set(value) {
            viewport.showComponentGizmos = value
        }
    var showSkeleton: Boolean
        get() = viewport.showSkeleton
        set(value) {
            viewport.showSkeleton = value
        }
    var showColliders: Boolean
        get() = viewport.showColliders
        set(value) {
            viewport.showColliders = value
        }
    var selectedNode: () -> SceneObject?
        get() = viewport.selectedNode
        set(value) {
            viewport.selectedNode = value
        }
    var selection: () -> Vec3f?
        get() = viewport.selection
        set(value) {
            viewport.selection = value
        }
    var viewportWidth: Float
        get() = viewport.viewportWidth
        set(value) {
            viewport.viewportWidth = value
        }
    var viewportHeight: Float
        get() = viewport.viewportHeight
        set(value) {
            viewport.viewportHeight = value
        }

    /** Frames [root] in the underlying [viewport]. */
    fun frameBounds(root: SceneObject): Boolean = viewport.frameBounds(root)

    /** How far the effect has been simulated. */
    var time by mutableStateOf(0f)
        private set

    /** Where the timeline of the effect is, which the rules of its sections may have taken off [time]. */
    var timelineTime by mutableStateOf(0f)
        private set

    /** What the effect reads as `d.` in the preview, where there is no handle. */
    var data: Map<String, Float> = emptyMap()
        set(value) {
            field = value
            effect?.useData(value)
        }

    /** Bumped whenever [effect] changes or refreshes, so observers know to look again. */
    var revision by mutableStateOf(0)
        private set

    /** Particles alive, refreshed by the editor clock rather than read from the effect by the UI. */
    var liveParticles by mutableStateOf(0)
        private set

    var effect: VfxEffect? = null
        private set

    /** What the editor holds over the timeline; see [VfxEffect.held]. */
    var held: (SceneAddress, VfxProperty) -> FloatArray? = { _, _ -> null }

    /** Places the effect again after held timeline values changed. */
    fun repose() {
        effect?.repose()
    }

    private var lastFrameNanos = 0L
    private var pendingSeek = Float.NaN
    private var sourceRoot: SceneObject? = null
    private var sourceRevision = -1
    private var previewRoot: SceneObject? = null

    internal fun displayRoot(fallback: SceneObject): SceneObject = previewRoot ?: fallback

    internal fun node(address: SceneAddress): SceneObject? = previewRoot?.scene?.resolve(address)

    /** The document retains its authored state while the preview plays on its own scene. */
    internal fun sync(document: HollowIdeVfxDocument, asset: String): Boolean {
        val root = document.root
        if (sourceRoot === root && sourceRevision == document.revision) return false
        val current = previewRoot?.takeIf { sourceRoot === root }
        val next = if (current != null) {
            val contents = SceneTreePayload(
                name = root.name, enabled = root.enabled, pose = root.localTransform, base = root.sceneSource,
                ops = SceneTreeData.captureOps(root, syncOnly = false, includePendingSourceOps = true),
                hasPlacementHeader = true,
            )
            SceneTreeData.applyPayload(current, contents, syncOnly = false)
            current
        } else {
            val scene = Scene(ClientSceneContext())
            try {
                scene.create(root.name, checkNotNull(root.createdId)).also {
                    PrefabEvaluator.mountForEditing(it, document.prefab)
                }
            } catch (failure: Throwable) {
                scene.close()
                throw failure
            }.also {
                previewRoot?.scene?.close()
                previewRoot = it
            }
        }
        sourceRoot = root
        sourceRevision = document.revision
        if (sync(next, asset)) return true
        effect?.repose()
        revision++
        return false
    }

    internal fun sync(source: SceneObject, asset: String): Boolean {
        val next = source.vfxEffect()
        if (next == null) {
            if (effect != null) {
                effect = null
                time = 0f
                timelineTime = 0f
                liveParticles = 0
                revision++
            }
            return false
        }
        val replaced = next !== effect
        effect = next
        next.usePreviewDefaults(asset, VfxPlaneEnvironment(0.0), PREVIEW_SEED)
        next.held = { target, property -> held(target, property) }
        next.useData(data)
        if (!replaced) return false

        val at = timelineTime
        next.restart()
        next.update(0f)
        revision++
        time = 0f
        lastFrameNanos = 0L
        seek(at)
        return true
    }

    fun restart() {
        effect?.restart()
        time = 0f
        timelineTime = 0f
        lastFrameNanos = 0L
        refreshCount()
    }

    /** Seconds since the previous frame of the editor. */
    fun deltaSinceLastFrame(frameNanos: Long): Float {
        val previous = lastFrameNanos
        lastFrameNanos = frameNanos
        if (previous == 0L) return 0f
        return ((frameNanos - previous) / NANOS_PER_SECOND).toFloat().coerceIn(0f, MAX_STEP)
    }

    /** Moves the effect to [seconds]. */
    fun seek(seconds: Float) {
        val target = seconds.coerceAtLeast(0f)
        effect?.seek(time, target, MAX_CATCH_UP_STEPS, advance = ::advanceBy)
        time = target
        timelineTime = effect?.timelineTime ?: target
        refreshCount()
    }

    /** Asks for [seek] on the next frame. */
    fun requestSeek(seconds: Float) {
        pendingSeek = seconds
    }

    /** Runs the seek asked for since the last frame, if any; returns whether there was one. */
    fun applyPendingSeek(): Boolean {
        val target = pendingSeek
        if (target.isNaN()) return false
        pendingSeek = Float.NaN
        seek(target)
        return true
    }

    /** Advances the effect by [dt] seconds. */
    fun advanceBy(dt: Float) {
        val playing = effect ?: return

        val eye = viewport.cameraBasis().eye
        playing.camera.set(eye.x, eye.y, eye.z)
        playing.partialTick = TickHandler.partialTick
        playing.gameTime = TickHandler.clientFrame + TickHandler.partialTick
        playing.budget = VfxBudget.share(1)
        playing.update(dt)
        playing.updateFrame()
        time = playing.time
        timelineTime = playing.timelineTime
        refreshCount()
    }

    private fun refreshCount() {
        val count = effect?.particleCount ?: 0
        if (count != liveParticles) liveParticles = count
    }

    fun beginCameraDrag() = viewport.beginCameraDrag()
    fun orbit(totalX: Float, totalY: Float) = viewport.orbit(totalX, totalY)
    fun pan(totalX: Float, totalY: Float) = viewport.pan(totalX, totalY)
    fun zoom(scrollY: Float) = viewport.zoom(scrollY)
    fun advanceCamera(frameNanos: Long) = viewport.advanceCamera(frameNanos)
    fun cameraBasis(): SceneViewportState.Basis = viewport.cameraBasis()
    fun viewMatrix(shake: FloatArray? = null): Matrix4f = viewport.viewMatrix(shake)
    fun perspective(width: Float, height: Float): Matrix4f = viewport.perspective(width, height)
    fun panelMatrix(width: Float, height: Float): Matrix4f = viewport.panelMatrix(width, height)
    fun project(matrix: Matrix4f, point: Vector3f): Vector3f? = viewport.project(matrix, point)
    fun captureProjector(projector: GizmoProjector) = viewport.captureProjector(projector)

    /** Renders the scene hierarchy and active effect using [viewport]. */
    fun drawScene(scope: UiCanvasDrawScope, root: SceneObject?, renderVfxEffect: Boolean = effect != null) =
        viewport.drawScene(scope, root, if (renderVfxEffect) effect else null)

    fun draw(scope: UiCanvasDrawScope) = drawScene(scope, root = null, renderVfxEffect = true)

    /** Releases the viewport GPU target and detaches preview control from [effect]. */
    fun close() {
        effect?.previewControlled = false
        effect = null
        previewRoot?.scene?.close()
        previewRoot = null
        sourceRoot = null
        viewport.close()
    }

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000.0
        const val MAX_STEP = 0.25f
        const val PREVIEW_SEED = 0x5EED
        const val MAX_CATCH_UP_STEPS = 90
    }
}
