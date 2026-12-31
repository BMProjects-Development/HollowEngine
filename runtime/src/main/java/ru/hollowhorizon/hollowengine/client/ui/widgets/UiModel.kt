package ru.hollowhorizon.hollowengine.client.ui.widgets

import androidx.compose.runtime.*
import com.mojang.blaze3d.systems.RenderSystem
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import net.minecraft.client.Minecraft
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.ModelSpace
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.ModelAnimator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.fillAnimationVariables
import ru.hollowhorizon.hollowengine.client.models.internal.manager.ModelLoader
import ru.hollowhorizon.hollowengine.client.render.DebugLines
import ru.hollowhorizon.hollowengine.client.render.DebugShapes
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.scene.update
import ru.hollowhorizon.hollowengine.common.scene.pose.NodePoseDriver
import ru.hollowhorizon.hollowengine.client.scene.mountModelAsset
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneMotionPreview
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.common.animation.AnimationAssets
import ru.hollowhorizon.hollowengine.common.animation.ModelAnimations
import ru.hollowhorizon.hollowengine.common.models.AnimationExpression
import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.models.Animator
import ru.hollowhorizon.hollowengine.common.models.ClipAnimationLayerSpec
import ru.hollowhorizon.hollowengine.common.models.LayerBlendMode
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.isValidRL
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.UUID

/** Snapshot shared by the preview, inspector and timeline for a single published asset. */
internal class ModelViewerInfo(
    val model: Model = Model.EMPTY,
    val triangles: Int = 0,
    val nodeCount: Int = 0,
    val shapekeys: Int = 0,
    val animations: List<AnimationClip> = emptyList(),
)

/**
 * Holds a model preview's mounted asset, animation playback controls, and its shared
 * [SceneViewportState] (orbit camera, display toggles, and offscreen 3D rendering).
 */
@Stable
class ModelViewerState(
    model: String,
    val viewport: SceneViewportState = SceneViewportState(
        initialDistance = INITIAL_DISTANCE,
        initialYaw = ModelSpace.FRONT_CAMERA_YAW,
        initialPitch = INITIAL_PITCH,
        initialTargetY = INITIAL_TARGET_Y,
    ),
    private val previewMotion: Boolean = false,
) : OrbitCamera by viewport, AutoCloseable {
    var model: String by mutableStateOf(model)
        private set

    private var preview by mutableStateOf(newPreview())
    private fun newPreview() = lazy { loadModel(model) }
    val mount: ClientModelMount get() = preview.value
    internal val mountedRoot: SceneObject?
        get() = preview.takeIf { it.isInitialized() }?.value?.takeIf { it.isMounted }?.sceneRoot

    internal val poseDriver = NodePoseDriver()
    val animator: ModelAnimator get() = poseDriver.animator

    var showGrid: Boolean
        get() = viewport.showFloor
        set(value) {
            viewport.showFloor = value
        }

    var showWireframe: Boolean
        get() = viewport.showWireframe
        set(value) {
            viewport.showWireframe = value
        }

    var showBoundingBox: Boolean
        get() = viewport.showBoundingBox
        set(value) {
            viewport.showBoundingBox = value
        }

    var autoRotate: Boolean
        get() = viewport.autoRotate
        set(value) {
            viewport.autoRotate = value
        }

    /** Where the selection of the editor showing the preview is, in model space. */
    var selection: () -> Vec3f?
        get() = viewport.selection
        set(value) {
            viewport.selection = value
        }

    var decalOverlay: ((String) -> Boolean)?
        get() = viewport.decalOverlay
        set(value) {
            viewport.decalOverlay = value
        }

    var debugBackdrop: ((DebugLines.Batch) -> Unit)?
        get() = viewport.debugBackdrop
        set(value) {
            viewport.debugBackdrop = value
        }

    var debugFill: ((DebugShapes.Batch) -> Unit)?
        get() = viewport.debugFill
        set(value) {
            viewport.debugFill = value
        }

    var debugDraw: ((DebugLines.Batch) -> Unit)?
        get() = viewport.debugDraw
        set(value) {
            viewport.debugDraw = value
        }

    var effectClock: (() -> Float)?
        get() = viewport.effectClock
        set(value) {
            viewport.effectClock = value
        }

    var effectEmitting: ((owner: SceneObject, bindingId: UUID, seconds: Float) -> Boolean)?
        get() = viewport.effectEmitting
        set(value) {
            viewport.effectEmitting = value
        }

    var playsSounds: Boolean
        get() = viewport.playsSounds
        set(value) {
            viewport.playsSounds = value
        }

    var selectedAnimation by mutableStateOf(0)

    private val playing = mutableStateListOf<Int>()
    private val animationWeights = mutableMapOf<String, Float>()
    private val animationContext = AnimatorEvaluationContext()
    private var configuredAnimationNames = emptyList<String>()
    private var animationWeightVariables = emptyList<String>()

    var nodeVisibilityRevision by mutableStateOf(0)
        private set

    val modelFlow: StateFlow<Model> get() = mount.flow

    @Composable
    internal fun collectInfo(): State<ModelViewerInfo> {
        val current = mount
        return produceState(ModelViewerInfo(), current, AnimationAssets.revision) {
            current.flow.collect {
                current.ensureReady()
                value = ModelViewerInfo(
                    current.model, current.triangles, current.scenePoseNodes.size, current.shapekeys, animations,
                )
            }
        }
    }

    /** One wheel notch; the camera zooms smoothly toward its target distance. */
    fun zoomBy(scrollY: Float) = viewport.zoom(scrollY)

    /** The model's runtime node hierarchy (roots), for inspection UIs. */
    val nodes: List<SceneObject>
        get() {
            mount.ensureReady()
            return mount.nodes
        }

    private var clipsFor: Model? = null
    private var clipsOwner: String? = null
    private var clipsRevision = -1
    private var clips: List<AnimationClip> = emptyList()

    /** Refresh on model replacement, resource reload or publication of an edited companion. */
    val animations: List<AnimationClip>
        get() {
            mount.ensureReady()
            val loaded = mount.model
            val revision = AnimationAssets.revision
            if (loaded !== clipsFor || model != clipsOwner || clipsRevision != revision) {
                clips = if (loaded === Model.EMPTY) emptyList() else ModelAnimations.catalog(model, loaded.animationsByName)
                clipsFor = loaded
                clipsOwner = model
                clipsRevision = revision
            }
            return clips
        }

    val triangles: Int
        get() {
            mount.ensureReady()
            return mount.triangles
        }

    val shapekeys: Int
        get() {
            mount.ensureReady()
            return mount.shapekeys
        }

    val currentAnimation: AnimationClip? get() = animations.getOrNull(selectedAnimation)

    val currentAnimationProgress: Float
        get() {
            val animation = currentAnimation ?: return 0f
            if (animation.duration <= 0f) return 0f
            return ((animator.layerTime(previewLayerId(animation.name)) ?: 0f) / animation.duration).coerceIn(
                0f, 1f
            )
        }

    fun isPlaying(index: Int): Boolean = index in playing

    /** Whether anything is still moving (auto-rotate, active playback, or a weight still fading). */
    fun isAnimating(): Boolean =
        autoRotate || playing.isNotEmpty() || animationWeights.values.any { it > ANIMATION_WEIGHT_EPSILON }

    fun selectAnimation(index: Int) {
        val count = animations.size
        if (count == 0) {
            selectedAnimation = 0
            return
        }
        selectedAnimation = ((index % count) + count) % count
    }

    /** Centers the model and zooms the camera to fill [share] of the panel; false while no bounds exist. */
    fun frame(share: Float = FRAME_SHARE): Boolean = viewport.frameBounds(mount.sceneRoot, share)

    /** Plays the clip called [name] and nothing else; false while the model has no such clip. */
    fun playOnly(name: String): Boolean {
        val index = animations.indexOfFirst { it.name == name }
        if (index < 0) return false
        selectedAnimation = index
        if (playing.singleOrNull() != index) {
            playing.clear()
            playing.add(index)
        }
        return true
    }

    /** Toggles playback of the current animation; [updatePose] fades its weight over [AnimBlendTime]. */
    fun togglePlayback() {
        val index = selectedAnimation
        if (animations.getOrNull(index) == null) return
        if (index in playing) playing.remove(index) else playing.add(index)
    }

    /** Toggles a node's visibility (cascades to its children) and refreshes any tree UI. */
    fun toggleNodeVisibility(node: SceneObject) {
        node.isVisible = !node.localVisible
        nodeVisibilityRevision++
    }

    /** Returns the bones under panel coordinates ([x], [y]), nearest first. */
    fun bonesAt(x: Float, y: Float, radius: Float = PICK_RADIUS): List<SceneObject> =
        viewport.bonesAt(mount.sceneRoot, x, y, radius)

    /** Advances animation layer weights and evaluates the model pose for the current frame. */
    fun updatePose() {
        val step = (TickHandler.deltaFrameTime / AnimBlendTime).coerceIn(0f, 1f)
        val animations = animations
        val activeAnimationNames = animations.mapTo(HashSet()) { it.name }
        animationWeights.keys.removeIf { it !in activeAnimationNames }
        animations.forEachIndexed { index, animation ->
            val target = if (index in playing) 1f else 0f
            val weight = animationWeights[animation.name] ?: 0f
            val nextWeight = weight + (target - weight) * step
            if (target == 0f && nextWeight <= ANIMATION_WEIGHT_EPSILON) {
                animationWeights.remove(animation.name)
            } else {
                animationWeights[animation.name] = nextWeight
            }
        }

        configurePreviewAnimator(animations)

        fillAnimationVariables(
            animationContext, null, TickHandler.partialTick, Minecraft.getInstance().level?.gameTime ?: 0L,
        )
        animationContext.time = TickHandler.gameTime
        animations.indices.forEach { index ->
            animationContext.variables[animationWeightVariables[index]] = animationWeights[animations[index].name] ?: 0f
        }
        poseDriver.update(mount, animationContext)
    }

    /** Updates animation pose and renders the model scene via [viewport]. */
    fun draw(scope: UiCanvasDrawScope) {
        updatePose()
        viewport.drawScene(scope, mount.sceneRoot)
    }

    private fun detachMount(): ClientModelMount? {
        val previous = preview.takeIf { it.isInitialized() }?.value ?: return null
        preview = newPreview()
        poseDriver.reset()
        clipsFor = null
        clipsOwner = null
        clips = emptyList()
        return previous
    }

    internal fun retireMount() {
        val previous = detachMount() ?: return
        RenderSystem.recordRenderCall { previous.close() }
    }

    internal fun resetPreviewScene() {
        retireMount()
        mount.ensureReady()
    }

    /** Detach only the scene and renderer captured by this tab's last frame. */
    internal fun detach(): AutoCloseable {
        val previous = detachMount()
        val renderer = viewport.detachRenderer()
        viewport.selectedNode = { null }
        viewport.selectedComponentId = { null }
        viewport.decalOverlay = null
        return AutoCloseable { renderer.use { previous?.close() } }
    }

    internal fun retire() {
        val previous = detach()
        RenderSystem.recordRenderCall { previous.close() }
    }

    override fun close() = detach().close()

    /** Rebuilds only when the loaded model's animation set changes, including resource hot reloads. */
    private fun configurePreviewAnimator(animations: List<AnimationClip>) {
        if (animations.size == configuredAnimationNames.size && animations.indices.all { animations[it].name == configuredAnimationNames[it] }) return

        val names = animations.map { it.name }
        configuredAnimationNames = names
        animationWeightVariables = names.indices.map(::previewWeightVariable)
        animationContext.variables.clear()
        animator.configure(
            Animator(
                layers = names.mapIndexed { index, animation ->
                    ClipAnimationLayerSpec(
                        id = previewLayerId(animation),
                        animation = animation,
                        playMode = AnimationPlayMode.Loop,
                        weight = AnimationExpression("v.${animationWeightVariables[index]}"),
                        blendMode = LayerBlendMode.Additive,
                    )
                },
            )
        )
    }

    private fun loadModel(model: String): ClientModelMount {
        fun mount(location: String): ClientModelMount {
            if (!previewMotion) return mountModelAsset(location)
            val scene = Scene(ClientSceneContext(runsScripts = false), SceneMotionPreview())
            try {
                return mountModelAsset(location, scene.create("model")).also { it.attachOwnedScene(scene) }
            } catch (failure: Exception) {
                scene.close()
                throw failure
            }
        }
        return try {
            require(model.isValidRL()) { "Invalid model id: $model" }
            mount(model)
        } catch (_: Exception) {
            mount(ModelLoader.FALLBACK_MODEL.toString())
        }
    }

    companion object {
        private const val INITIAL_DISTANCE = 3.2f
        private const val INITIAL_PITCH = 15f
        private const val INITIAL_TARGET_Y = 0.8f
        private const val FRAME_SHARE = 0.78f
    }
}

private fun previewLayerId(animation: String): String = "preview:$animation"

private fun previewWeightVariable(index: Int): String = "preview_animation_${index}_weight"

private const val AnimBlendTime = 0.25f
private const val ANIMATION_WEIGHT_EPSILON = 0.001f
private const val PICK_RADIUS = 7f

/**
 * A 3D model preview backed by [SceneViewportState]: renders [state]'s [ClientModelMount] into
 * an offscreen target and handles orbit, pan, and zoom input.
 */
@Composable
fun Model(
    state: ModelViewerState,
    id: String? = null,
    tags: Iterable<String> = emptyList(),
    modifier: Modifier? = null,
    onDrag: ((UiEvent) -> Boolean)? = null,
) {
    LaunchedEffect(state) {
        while (isActive) withFrameNanos(state.viewport::advanceCamera)
    }
    DisposableEffect(state) {
        onDispose { state.viewport.retireRenderer() }
    }
    Box(
        id = id,
        tags = tags,
        modifier = Modifier
            .onPlaced { rect ->
                state.viewport.viewportWidth = rect.width
                state.viewport.viewportHeight = rect.height
            }
            .input(hoverable = true, draggable = true)
            .cursor(UiCursorShape.HAND)
            .onPress { event ->
                if (event.button == GLFW.GLFW_MOUSE_BUTTON_RIGHT || event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                    state.viewport.beginCameraDrag()
                }
            }
            .onDrag { event ->
                if (onDrag?.invoke(event) == true) {
                    event.consume()
                } else if (event.button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                    state.viewport.pan(event.dragTotalX, event.dragTotalY)
                } else {
                    state.viewport.orbit(event.dragTotalX, event.dragTotalY)
                }
                event.consume()
            }
            .onScroll { event ->
                state.zoomBy(event.scrollY)
                event.consume()
            }
            .drawBehind(key = listOf(state.viewport.viewRevision, state.model, state.nodeVisibilityRevision)) {
                state.draw(this)
            }
            .then(modifier ?: Modifier),
    )
}
