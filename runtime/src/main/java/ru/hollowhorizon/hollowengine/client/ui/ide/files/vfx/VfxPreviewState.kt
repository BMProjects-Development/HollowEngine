package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.joml.Matrix4f
import java.util.UUID
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.editor.GizmoProjector
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.ui.ChangeSignal
import ru.hollowhorizon.hollowengine.client.ui.UiCanvasDrawScope
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.previewEmitter
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmitterSpec
import ru.hollowhorizon.hollowengine.client.ui.widgets.OrbitCamera
import ru.hollowhorizon.hollowengine.client.ui.widgets.SceneViewportState
import ru.hollowhorizon.hollowengine.client.vfx.SceneVfxEffects
import ru.hollowhorizon.hollowengine.client.vfx.VfxBudget
import ru.hollowhorizon.hollowengine.client.vfx.VfxPlaneEnvironment
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.common.events.factory.EventSubscription
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngineOrNull
import ru.hollowhorizon.hollowengine.client.scene.forEachSceneEffect
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSurface
import ru.hollowhorizon.hollowengine.common.ui.scene.UiWidget
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

/**
 * Playback state and offscreen preview controller for a scene with standalone VFX components,
 * backed by the shared [SceneViewportState] for camera, display toggles, and offscreen rendering.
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

    /** How far the preview has been simulated. */
    var time by mutableStateOf(0f)
        private set

    /** What VFX expressions read as `d.` in the preview, where there is no handle. */
    var data: Map<String, Float> = emptyMap()
        set(value) {
            field = value
            runtime?.useData(value)
        }

    private val changes = ChangeSignal()

    /** Bumped whenever the preview scene changes or refreshes, so observers know to look again. */
    val revision: Int get() = changes.version

    /** Particles in active emitters across all preview views, excluding suspended groups. */
    var liveParticles by mutableStateOf(0)
        private set

    private val runtimeScene: Scene?
        get() = runtimeRoot?.takeUnless { it.isRemoved || it.scene.isClosed }?.scene
    val runtime: SceneVfxEffects? get() = runtimeScene?.vfxEffects

    /** Places standalone VFX components again after external pose edits. */
    fun repose() {
        runtime?.repose()
    }

    private var lastFrameNanos = 0L
    private var sourceRoot: SceneObject? = null
    private var sourceRevision = -1
    private val poses = PreviewPoseChanges()
    private var hierarchySubscription: EventSubscription? = null

    /** Drop local interactions on the next sync without moving the playback clock. */
    internal fun invalidateSource() {
        sourceRevision = -1
    }
    internal var configurePreview: (Scene) -> Unit = {}
    internal var runsScripts = false
        set(value) {
            if (field == value) return
            field = value
            invalidateSource()
        }

    internal var onSourceChanged: (() -> Unit)? = null
    internal var worldSpace: () -> SceneWorldSpace = { SceneWorldSpace.IDENTITY }
    internal var previewRoot by mutableStateOf<SceneObject?>(null)
        private set
    private var runtimeRoot: SceneObject? = null

    internal fun node(address: SceneAddress): SceneObject? = previewRoot?.let {
        if (it.parent != null && !address.relative && !address.isExternal && address.path.firstOrNull() == it.name)
            it.resolveRelative(address.path.drop(1))
        else it.scene.resolve(address)
    }

    internal fun resolve(owner: ComponentOwner, id: UUID, config: ComponentConfig): ComponentConfig {
        if (config.fullySpecified) return config
        changes.observe()
        val target = if (owner is Scene) previewRoot?.scene else node(owner.ownerAddress)
        val component = target?.component(id) as? Component ?: return config
        if (!config.type.type.java.isInstance(component)) return config
        return target.scene.extensionOrNull<ComponentDefaults>()?.resolve(component, config) ?: config
    }

    internal var error by mutableStateOf<String?>(null)
        private set

    /** The document retains its authored state while the preview plays on its own scene. */
    internal fun sync(document: HollowIdeVfxDocument, asset: String): Boolean {
        val root = document.root
        val docRevision = document.prefabDocument.revision
        if (sourceRoot === root && sourceRevision == docRevision) return false
        return try {
            synchronize(document, asset, root, docRevision).also { error = null }
        } catch (failure: Exception) {
            detach().close()
            sourceRoot = root
            sourceRevision = docRevision
            error = failure.message ?: failure.javaClass.simpleName
            false
        }
    }

    private fun synchronize(document: HollowIdeVfxDocument, asset: String, root: SceneObject, docRevision: Int): Boolean {
        val widget = root.hasType<UiWidget>(true)
        val particle = !widget && document.prefab.previewEmitter()
        val movable = !widget && !particle && document.prefab.ownerType == PrefabOwner.SCENE
        val current = previewRoot?.takeIf { sourceRoot === root && it.scene.context.runsScripts == runsScripts &&
            (it.scene.transformParent is SceneMotionPreview) == movable &&
            (it.parent?.hasEnabledComponent<UiSurface>() == true) == widget &&
            (it.parent?.hasEnabledComponent<VfxEmitterSpec>() == true) == particle }
        val next = if (current != null) {
            if (sourceRevision < 0 || !poses.applyChanges(document.prefabDocument, current)) {
                current.scene.poseEngineOrNull?.resetDrivers()
                val branch = ScenePrefab.branch(root, includeScene = !widget && !particle)
                poses.bind(document.prefabDocument, current, branch)
                PrefabOverrides.replace(current, branch, includeScene = !widget && !particle)
            }
            current
        } else {
            val scene = Scene(ClientSceneContext(placement = worldSpace, runsScripts = runsScripts), if (movable) SceneMotionPreview(worldSpace) else null)
            try {
                scene.setExtension(ComponentDefaults())
                if (runsScripts) configurePreview(scene)
                val display = if (widget) {
                    scene.create("preview").apply { addComponent<UiSurface>() }.create(root.name)
                } else if (particle) {
                    scene.create("preview").apply { addComponent<VfxEmitterSpec>() }.create(root.name)
                } else scene.create(root.name)
                display.also {
                    poses.bind(document.prefabDocument, it, document.prefab)
                    PrefabOpApplier.mountForEditing(it, document.prefab)
                }
            } catch (failure: Throwable) {
                poses.close()
                scene.close()
                throw failure
            }.also {
                hierarchySubscription?.close()
                previewRoot?.scene?.close()
                previewRoot = it
                hierarchySubscription = scene.onChanged.register { event ->
                    if (event is SceneChangedEvent.Hierarchy || event is SceneChangedEvent.Activity) changes.markChanged()
                }
            }
        }
        sourceRoot = root
        sourceRevision = docRevision
        onSourceChanged?.invoke()
        if (sync(next, asset)) return true
        runtime?.repose()
        changes.markChanged()
        return false
    }

    internal fun sync(source: SceneObject, asset: String): Boolean {
        val replaced = source !== runtimeRoot
        runtimeRoot = source
        val next = source.scene.vfxEffects
        if (next != null) {
            next.asset = asset
            next.environment = VfxPlaneEnvironment(0.0)
            next.useSeed(PREVIEW_SEED)
            next.useData(data)
        }
        if (!replaced) return false

        val at = time
        next?.restart()
        next?.update(0f)
        changes.markChanged()
        time = 0f
        lastFrameNanos = 0L
        if (at > 0f) seek(at)
        refreshCount()
        return true
    }

    fun restart() {
        onSourceChanged?.invoke()
        runtime?.restart()
        time = 0f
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

    /** Moves the preview simulation to [seconds]. */
    fun seek(seconds: Float) {
        val target = seconds.coerceAtLeast(0f)
        runtime?.seek(time, target, MAX_CATCH_UP_STEPS, advance = ::advanceBy)
        time = target
        refreshCount()
    }

    internal fun timelineAdvanced(seconds: Float) {
        time = seconds
        refreshCount()
    }

    /** Advances standalone VFX components by [dt] seconds. */
    fun advanceBy(dt: Float) {
        val playing = runtime
        if (playing != null) {
            val eye = viewport.cameraBasis().eye
            playing.camera.set(eye.x, eye.y, eye.z)
            playing.partialTick = TickHandler.partialTick
            playing.gameTime = TickHandler.clientFrame + TickHandler.partialTick
            playing.budget = VfxBudget.share(1)
            playing.update(dt)
            playing.updateFrame()
            time = playing.time
        } else {
            time += dt
        }
        refreshCount()
    }

    private fun refreshCount() {
        var count = 0
        runtimeScene?.forEachSceneEffect { effects ->
            count += effects.emitters.sumOf { if (it.isNodeActive) it.particles.count else 0 }
        }
        if (count != liveParticles) liveParticles = count
    }

    fun beginCameraDrag() = viewport.beginCameraDrag()
    fun orbit(totalX: Float, totalY: Float) = viewport.orbit(totalX, totalY)
    fun pan(totalX: Float, totalY: Float) = viewport.pan(totalX, totalY)
    fun zoom(scrollY: Float) = viewport.zoom(scrollY)
    fun advanceCamera(frameNanos: Long) = viewport.advanceCamera(frameNanos)
    fun cameraBasis(): SceneViewportState.Basis = viewport.cameraBasis()
    fun viewMatrix(): Matrix4f = viewport.viewMatrix()
    fun perspective(width: Float, height: Float): Matrix4f = viewport.perspective(width, height)
    fun panelMatrix(width: Float, height: Float): Matrix4f = viewport.panelMatrix(width, height)
    fun project(matrix: Matrix4f, point: Vector3f): Vector3f? = viewport.project(matrix, point)
    fun captureProjector(projector: GizmoProjector) = viewport.captureProjector(projector)

    /** Renders the scene hierarchy and active VFX components using [viewport]. */
    fun drawScene(scope: UiCanvasDrawScope, root: SceneObject?, externalVfxUpdate: Boolean = false) =
        viewport.drawScene(scope, root, externalVfxUpdate)

    fun draw(scope: UiCanvasDrawScope) = drawScene(scope, root = runtimeRoot, externalVfxUpdate = true)

    /** Detach on the UI owner before queuing disposal of this particular scene and its GPU resources. */
    internal fun detach(): AutoCloseable {
        poses.close()
        hierarchySubscription?.close()
        hierarchySubscription = null
        val scene = previewRoot?.scene
        val renderer = viewport.detachRenderer()
        runtimeRoot = null
        previewRoot = null
        sourceRoot = null
        sourceRevision = -1
        lastFrameNanos = 0L
        liveParticles = 0
        return AutoCloseable { renderer.use { scene?.close() } }
    }

    fun close() = detach().close()

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000.0
        const val MAX_STEP = 0.25f
        const val PREVIEW_SEED = 0x5EED
        const val MAX_CATCH_UP_STEPS = 90
    }
}
