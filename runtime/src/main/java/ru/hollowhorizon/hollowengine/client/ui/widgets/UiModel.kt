package ru.hollowhorizon.hollowengine.client.ui.widgets

import androidx.compose.runtime.*
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.PoseStack
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.LightTexture
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.util.Mth
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.decals.DecalDraw
import ru.hollowhorizon.hollowengine.client.decals.DecalGround
import ru.hollowhorizon.hollowengine.client.decals.DecalRenderer
import ru.hollowhorizon.hollowengine.client.editor.ModelPreviewAxes
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.ModelAnimator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.fillAnimationVariables
import ru.hollowhorizon.hollowengine.client.models.internal.manager.ModelLoader
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.MODEL_RENDER_PARAMS_KEY
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.ModelRenderParams
import ru.hollowhorizon.hollowengine.client.models.internal.v2.isNodeVisible
import ru.hollowhorizon.hollowengine.client.render.*
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.ModelPoseDriver
import ru.hollowhorizon.hollowengine.client.scene.mountModelAsset
import ru.hollowhorizon.hollowengine.client.sounds.sounds
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import ru.hollowhorizon.hollowengine.client.decals.decalsOrNull
import ru.hollowhorizon.hollowengine.client.vfx.VFX_VIEW_KEY
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDrawList
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxFrameRenderer
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxView
import ru.hollowhorizon.hollowengine.client.vfx.render.meshesOrNull
import ru.hollowhorizon.hollowengine.client.vfx.render.ofCamera
import ru.hollowhorizon.hollowengine.client.vfx.vfxOrNull
import ru.hollowhorizon.hollowengine.common.models.AnimationExpression
import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.models.Animator
import ru.hollowhorizon.hollowengine.common.models.ClipAnimationLayerSpec
import ru.hollowhorizon.hollowengine.common.models.LayerBlendMode
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.isValidRL
import ru.hollowhorizon.hollowengine.common.utils.math.*
import java.util.UUID
import kotlin.math.hypot
import kotlin.math.min

/**
 * Holds everything a [Model] preview needs: which model to show, the orbit-camera parameters (yaw /
 * pitch / zoom / pan) and the display toggles.
 */
@Stable
class ModelViewerState(model: String) : OrbitCamera {
    var model: String by mutableStateOf(model)
        private set

    var mount: ClientModelMount by mutableStateOf(loadModel(model))
        private set

    internal val poseDriver = ModelPoseDriver()
    val animator: ModelAnimator get() = poseDriver.animator

    override var yaw by mutableStateOf(0f)
    override var pitch by mutableStateOf(0f)
    private val zoomSpring = SpringZoom(1f, min = 0.1f, max = 10f, perNotch = ModelZoomPerNotch)
    val zoom: Float get() = zoomSpring.value
    var offsetX by mutableStateOf(0f)
    var offsetY by mutableStateOf(0f)

    /** The point of the model the camera circles, which [offsetX] and [offsetY] slide the view from. */
    var pivot by mutableStateOf(Vec3f.ZERO)
        private set

    /** Where the selection of the editor showing the preview is, in model space; see [OrbitCamera.selectionCenter]. */
    var selection: () -> Vec3f? = { null }

    var showGrid by mutableStateOf(true)
    var showBoundingBox by mutableStateOf(false)
    var showWireframe by mutableStateOf(false)
    var autoRotate by mutableStateOf(false)

    var selectedAnimation by mutableStateOf(0)

    private val playing = mutableStateListOf<Int>()
    private val animationWeights = mutableMapOf<String, Float>()
    private val animationContext = AnimatorEvaluationContext()
    private var configuredAnimationNames = emptyList<String>()
    private var animationWeightVariables = emptyList<String>()

    var nodeVisibilityRevision by mutableStateOf(0)
        private set

    /** Lines drawn among the model rather than over it, which it hides where it is in front: a floor. */
    var debugBackdrop: ((DebugLines.Batch) -> Unit)? = null

    /** Solid shapes drawn over the model, under [debugDraw]'s lines. */
    var debugFill: ((DebugShapes.Batch) -> Unit)? = null
    var debugDraw: ((DebugLines.Batch) -> Unit)? = null
    private var lastRect = UiRect.Zero

    val modelFlow: StateFlow<Model> get() = mount.flow

    /** One wheel notch; the scale springs to where it sends it. */
    fun zoomBy(scrollY: Float) = zoomSpring.scroll(scrollY)

    internal fun advanceZoom(frameNanos: Long) = zoomSpring.advance(frameNanos)

    /** The model's runtime node hierarchy (roots), for inspection UIs. */
    val nodes: List<SceneObject>
        get() {
            mount.ensureReady()
            return mount.nodes
        }

    /** Snapshot of the loaded animations (empty while the model is still streaming in). */
    val animations: List<AnimationClip>
        get() {
            mount.ensureReady()
            return mount.animations.toList()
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

    /** Centers the model and zooms it to fill [share] of the panel; false while it has no geometry to measure. */
    fun frame(share: Float = FRAME_SHARE): Boolean {
        val bounds = mount.calculateBounds() ?: return false
        val size = bounds.span
        if (size <= 0f) return false
        focus(bounds.center)
        zoomSpring.snapTo(share / size)
        return true
    }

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

    /** Toggles playback of the current animation; render() fades its weight in/out over [AnimBlendTime]. */
    fun togglePlayback() {
        val index = selectedAnimation
        if (animations.getOrNull(index) == null) return
        if (index in playing) {
            playing.remove(index)
        } else {
            playing.add(index)
        }
    }

    /** Toggles a node's visibility (cascades to its children) and refreshes any tree UI. */
    fun toggleNodeVisibility(node: SceneObject) {
        node.isNodeVisible = !node.isNodeVisible
        nodeVisibilityRevision++
    }

    /**
     * Where a point of the model lands on screen, relative to the panel.
     */
    fun project(point: Vec3f): Vec3f = MutableVec3f().also { viewMatrix().transform(point, 1f, it) }

    /**
     * The bones under the pointer, nearest first.
     */
    fun bonesAt(x: Float, y: Float, radius: Float = PICK_RADIUS): List<SceneObject> {
        val matrix = viewMatrix()
        val head = MutableVec3f()
        val tail = MutableVec3f()

        return SkeletonLayout.of(mount.sceneRoot).mapNotNull { bone ->
            matrix.transform(bone.head, 1f, head)
            matrix.transform(bone.tail, 1f, tail)
            val distance = distanceToSegment(x, y, head, tail)
            if (distance <= radius) bone.node to distance else null
        }.sortedBy { it.second }.map { it.first }
    }

    private fun distanceToSegment(x: Float, y: Float, head: Vec3f, tail: Vec3f): Float {
        val dx = tail.x - head.x
        val dy = tail.y - head.y
        val lengthSquared = dx * dx + dy * dy
        if (lengthSquared < 1.0e-6f) return hypot(head.x - x, head.y - y)

        val along = (((x - head.x) * dx + (y - head.y) * dy) / lengthSquared).coerceIn(0f, 1f)
        return hypot(head.x + dx * along - x, head.y + dy * along - y)
    }

    /** The size of the panel the preview was last drawn into. */
    val panelWidth: Float get() = lastRect.width
    val panelHeight: Float get() = lastRect.height

    /** How many panel pixels one unit of the model spans; the preview has no perspective. */
    val pixelsPerUnit: Float get() = min(lastRect.width, lastRect.height) * zoom

    /** Model space to panel pixels, y down, z toward the viewer: [project] as a matrix. */
    fun panelMatrix(): Matrix4f =
        Matrix4f().translate(lastRect.width / 2f + offsetX * zoom, lastRect.height / 2f + offsetY * zoom, 0f)
            .scale(pixelsPerUnit, -pixelsPerUnit, pixelsPerUnit).rotateX(pitch * Mth.DEG_TO_RAD)
            .rotateY((yaw + PREVIEW_FRONT_YAW) * Mth.DEG_TO_RAD).translate(-pivot.x, -pivot.y, -pivot.z)

    private fun viewMatrix(): Mat4f {
        val scale = pixelsPerUnit
        return MutableMat4f().translate(lastRect.width / 2f + offsetX * zoom, lastRect.height / 2f + offsetY * zoom, 0f)
            .scale(Vec3f(scale, -scale, scale)).rotate(pitch.deg, Vec3f.X_AXIS)
            .rotate((yaw + PREVIEW_FRONT_YAW).deg, Vec3f.Y_AXIS).translate(-pivot.x, -pivot.y, -pivot.z)
    }

    override val selectionCenter: Vec3f? get() = selection()

    override fun turnTo(yaw: Float, pitch: Float, around: Vec3f?) {
        val before = around?.let { toView(it - pivot) }
        this.yaw = yaw
        this.pitch = pitch
        if (around == null || before == null) return
        // The view has no perspective, so keeping a point in place is sliding the view by how far turning moved it.
        val after = toView(around - pivot)
        val base = min(lastRect.width, lastRect.height)
        offsetX += (before.x - after.x) * base
        offsetY -= (before.y - after.y) * base
    }

    override fun focus(point: Vec3f) {
        pivot = Vec3f(point.x, point.y, point.z)
        offsetX = 0f
        offsetY = 0f
    }

    override fun toView(world: Vec3f): Vec3f {
        val view = Quaternionf().rotateX(pitch * Mth.DEG_TO_RAD).rotateY((yaw + PREVIEW_FRONT_YAW) * Mth.DEG_TO_RAD)
            .transform(Vector3f(world.x, world.y, world.z))
        return Vec3f(view.x, view.y, view.z)
    }

    override fun anglesFor(back: Vec3f): Pair<Float, Float> =
        anglesAround(back, yawSign = -1f, yawOffset = PREVIEW_FRONT_YAW)

    override val axesFrame: QuatF get() = ModelPreviewAxes

    /** Renders the model into [rect] using [stack]; called from a `drawGl` block on the render thread. */
    fun render(rect: UiRect, stack: PoseStack) {
        lastRect = rect
        if (autoRotate) yaw = (yaw + 20f * TickHandler.deltaFrameTime) % 360f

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
        val sceneContext = mount.sceneRoot.scene.context as? ClientSceneContext
        sceneContext?.sounds?.updateAudition(playsSounds)
        mount.sceneRoot.scene.vfxEffects?.updatePreview(effectClock?.invoke(), effectEmitting)

        GL33.glDepthFunc(GL33.GL_LEQUAL)

        val centerX = rect.x + rect.width / 2f
        val centerY = rect.y + rect.height / 2f
        stack.translate(centerX + offsetX * zoom, centerY + offsetY * zoom, 0f)

        val baseSize = min(rect.width, rect.height)
        val scale = baseSize * zoom
        stack.scale(scale, -scale, scale)
        stack.mulPose(Quaternionf().rotateX(pitch * Mth.DEG_TO_RAD))
        stack.mulPose(Quaternionf().rotateY((yaw + PREVIEW_FRONT_YAW) * Mth.DEG_TO_RAD))
        stack.translate(-pivot.x, -pivot.y, -pivot.z)

        val current = mount
        val bounds = if (showBoundingBox) current.calculateBounds() else null

        if (showWireframe) GL33.glPolygonMode(GL33.GL_FRONT_AND_BACK, GL33.GL_LINE)
        RenderSystem.setShaderLights(CUSTOM_IMGUI_LIGHT_0, CUSTOM_IMGUI_LIGHT_1)

        val bufferSource = Minecraft.getInstance().renderBuffers().bufferSource()
        val modelToPanel = stack.last().pose()
        panelToModel.set(modelToPanel).invert()
        previewFrame.clear()
        try {
            mount.sceneRoot.scene.collectDraws(previewFrame, modelToPanel, LightTexture.FULL_BRIGHT)
            val opaqueView = RenderView(
                modelView = Matrix4f(RenderSystem.getModelViewMatrix()),
                projection = Matrix4f(RenderSystem.getProjectionMatrix()),
                isPreview = true,
            ).with(MODEL_RENDER_PARAMS_KEY, ModelRenderParams(wireframe = showWireframe))
            previewFrame.execute(opaqueView) { it == RenderPasses.OPAQUE }
            bufferSource.endBatch()
            val decals = previewFrame.decalsOrNull()?.draws.orEmpty()
            drawDecals(decals + decals.filter { draw -> draw.key?.let { decalOverlay?.invoke(it) } == true }
                .map(DecalDraw::asOverlay), stack)
            drawEffects(modelToPanel)
        } finally {
            previewFrame.clear()
            effectFrame.clear()
        }
        if (showWireframe) {
            GL33.glPolygonMode(GL33.GL_FRONT_AND_BACK, GL33.GL_FILL)
        }

        bounds?.let { (minCorner, maxCorner) ->
            OpenGLUtils.renderBoundingBox(stack, minCorner, maxCorner, Color.WHITE.withAlpha(0.75f))
        }

        debugBackdrop?.let { draw ->
            draw(DebugLines.batch(bufferSource, stack, DebugLines.PANEL_DEPTH))
            bufferSource.endBatch(DebugLines.PANEL_DEPTH)
        }
        debugFill?.let { fill ->
            fill(DebugShapes.batch(bufferSource, stack))
            bufferSource.endBatch(DebugShapes.PANEL)
        }
        debugDraw?.let { draw ->
            draw(DebugLines.batch(bufferSource, stack, DebugLines.PANEL))
            bufferSource.endBatch(DebugLines.PANEL)
        }
    }

    /** Which decals the preview also shows where they land, by the `bone/id` key of their attachment; none when null. */
    var decalOverlay: ((String) -> Boolean)? = null

    /** Draws the decals hung on the model, over the model itself, in the space the panel draws it in; the floor is at its feet. */
    private fun drawDecals(decals: List<DecalDraw>, stack: PoseStack) {
        if (decals.isEmpty()) return
        val view = VfxView.ofCamera(
            Matrix4f(RenderSystem.getModelViewMatrix()),
            Matrix4f(RenderSystem.getProjectionMatrix()),
            TickHandler.gameTime / TICKS_PER_SECOND,
            DecalGround.floor(Matrix4f(stack.last().pose()).invert()),
        )
        DecalRenderer.render(decals, view)
    }

    private val effectFrame = VfxDrawList()
    private val panelToModel = Matrix4f()
    private val previewFrame = RenderFrame(isPreview = true, viewToPreview = panelToModel)

    /**
     * The seconds the effects on the model play by, as a timeline's playhead, so they stand still while it does
     * and start over when it goes back; null plays them on the clock of the frames.
     */
    var effectClock: (() -> Float)? = null

    /**
     * Whether the effect [bindingId] on [owner] makes particles [seconds] into [effectClock], for playing it through again
     * after the clock goes back; null takes whether it makes them now as true for the whole way.
     */
    var effectEmitting: ((owner: SceneObject, bindingId: UUID, seconds: Float) -> Boolean)? = null

    /** Whether the sounds hung on the model play in the preview, as a montage editor plays them along its timeline. */
    var playsSounds = false

    /**
     * Draws the effects the model's bones carry over the model. They play in the model's own space, in blocks
     * as in the world, and are seen through the same matrices that put the model into the panel.
     */
    private fun drawEffects(modelToPanel: Matrix4f) {
        previewFrame.meshesOrNull()?.draws?.let(effectFrame.meshes::addAll)
        previewFrame.vfxOrNull()?.bindings?.forEach { binding ->
            binding.effect.collect(effectFrame, binding.placement.mulLocal(panelToModel))
        }
        val remainingPasses = previewFrame.activePasses(isPreview = true) { it.order > RenderPasses.OPAQUE.order }
        if (effectFrame.isEmpty && remainingPasses.isEmpty()) return

        val modelView = RenderSystem.getModelViewStack()
        modelView.pushMatrix()
        modelView.mul(modelToPanel)
        RenderSystem.applyModelViewMatrix()
        try {
            val mv = Matrix4f(modelView)
            val proj = Matrix4f(RenderSystem.getProjectionMatrix())
            val time = TickHandler.gameTime / TICKS_PER_SECOND
            val view = VfxView.ofCamera(mv, proj, time, DecalGround.floor())
            if (!effectFrame.isEmpty) VfxFrameRenderer.renderInPanel(effectFrame, view)
            previewFrame.execute(
                RenderView(mv, proj, time, isPreview = true, viewToLocal = panelToModel).with(VFX_VIEW_KEY, view),
            ) { it.order > RenderPasses.OPAQUE.order }
        } finally {
            modelView.popMatrix()
            RenderSystem.applyModelViewMatrix()
        }
    }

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

    private fun loadModel(model: String): ClientModelMount = try {
        require(model.isValidRL()) { "Invalid model id: $model" }
        mountModelAsset(model)
    } catch (_: Exception) {
        mountModelAsset(ModelLoader.FALLBACK_MODEL)
    }

    companion object {
        private const val PREVIEW_FRONT_YAW = 180f
        private const val FRAME_SHARE = 0.85f
        private const val TICKS_PER_SECOND = 20f
    }
}

private fun previewLayerId(animation: String): String = "preview:$animation"

private fun previewWeightVariable(index: Int): String = "preview_animation_${index}_weight"

/** Seconds an animation takes to fade fully in or out when toggled. */
private const val AnimBlendTime = 0.25f
private const val ANIMATION_WEIGHT_EPSILON = 0.001f

private const val PICK_RADIUS = 7f

private const val ModelGridSpacing = 36f
private val ModelGridColor = UiColor(0.62f, 0.7f, 0.85f, 0.14f)

/**
 * A 3D model preview: renders [state]'s [ClientModelMount] through the unified [RenderFrame]
 * inside a raw-GL canvas primitive ([drawBehind] + `drawGl`).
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
        while (isActive) withFrameNanos(state::advanceZoom)
    }
    Box(
        id = id,
        tags = tags,
        modifier = Modifier.input(hoverable = true, draggable = true).cursor(UiCursorShape.HAND).onDrag { event ->
            if (onDrag?.invoke(event) == true) {
                event.consume()
            } else if (event.button == 1) {
                val scale = state.zoom.coerceAtLeast(0.0001f)
                state.offsetX += event.deltaX / scale
                state.offsetY += event.deltaY / scale
            } else {
                state.orbitTo(
                    (state.yaw + event.deltaX / 3f) % 360f,
                    (state.pitch + event.deltaY / 3f).coerceIn(-90f, 90f)
                )
            }
            event.consume()
        }.onScroll { event ->
            state.zoomBy(event.scrollY)
            event.consume()
        }.drawBehind(key = state) {
            if (state.showGrid) drawGrid(state)
            drawGl { state.render(rect, poseStack) }
        }.then(modifier ?: Modifier),
    )
}

/** Draws a faint pan/zoom-following reference grid behind the model, in node-local coordinates. */
private fun UiCanvasDrawScope.drawGrid(state: ModelViewerState) {
    val width = size.width
    val height = size.height
    if (width <= 0f || height <= 0f) return

    val spacing = (ModelGridSpacing * state.zoom).coerceIn(8f, 512f)
    val paint = UiPaint.Color(ModelGridColor)

    var x = (state.offsetX * state.zoom + width / 2f) % spacing
    if (x < 0f) x += spacing
    while (x < width) {
        drawRect(UiRect(x, 0f, 1f, height), paint)
        x += spacing
    }

    var y = (state.offsetY * state.zoom + height / 2f) % spacing
    if (y < 0f) y += spacing
    while (y < height) {
        drawRect(UiRect(0f, y, width, 1f), paint)
        y += spacing
    }
}
