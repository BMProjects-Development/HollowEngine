package ru.hollowhorizon.hollowengine.client.ui.ide.files.prefab

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.LightTexture
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.util.Mth
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.decals.DecalGround
import ru.hollowhorizon.hollowengine.client.decals.DecalRenderer
import ru.hollowhorizon.hollowengine.client.decals.decalsOrNull
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.render.DebugLines
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.RenderPasses
import ru.hollowhorizon.hollowengine.client.render.RenderView
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.ensureModelsReady
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import ru.hollowhorizon.hollowengine.client.vfx.VFX_VIEW_KEY
import ru.hollowhorizon.hollowengine.client.vfx.render.*
import ru.hollowhorizon.hollowengine.client.vfx.vfx
import ru.hollowhorizon.hollowengine.client.vfx.vfxOrNull
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.calculateBounds
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import kotlin.math.exp
import kotlin.math.min

private const val PREVIEW_GRID_SPACING = 36f
private const val PREVIEW_FLOOR_RADIUS = 3
private const val PREVIEW_TICKS_PER_SECOND = 20f
private val PREVIEW_GRID_COLOR = UiColor(0.62f, 0.7f, 0.85f, 0.14f)
private val PREVIEW_LIGHT_0 = Vector3f(0.2f, 1.0f, -0.7f).normalize()
private val PREVIEW_LIGHT_1 = Vector3f(-0.2f, -1.0f, 0.7f).normalize()

private const val AXIS_X_COLOR = 0xFFE05252.toInt()
private const val AXIS_Y_COLOR = 0xFF52C46B.toInt()
private const val AXIS_Z_COLOR = 0xFF4D8FE8.toInt()
private const val FLOOR_GRID_COLOR = 0x448EA4C8

@Composable
internal fun PrefabPreviewPanel(root: SceneObject, source: String) {
    val state = remember(source) { PrefabPreviewState() }
    Box(
        id = "$source-preview",
        modifier = Modifier.size(100.percent, 100.percent).input(hoverable = true, draggable = true)
            .cursor(UiCursorShape.HAND).onPress { event ->
                state.beginDrag(event.button)
            }.onDrag { event ->
                state.drag(event.dragTotalX, event.dragTotalY)
                event.consume()
            }.onScroll { event ->
                state.zoomBy(event.scrollY)
                event.consume()
            }.drawBehind(key = "$source-${root.scene.revision}") {
                drawBackdropGrid(state)
                drawGl { state.render(root, rect, poseStack) }
            },
    )
}

private class PrefabPreviewState {
    var yaw = -35f
        private set
    var pitch = 24f
        private set
    var zoom = 0.25f
        private set
    var offsetX = 0f
        private set
    var offsetY = 0f
        private set

    private var dragButton = 0
    private var dragStartYaw = 0f
    private var dragStartPitch = 0f
    private var dragStartOffsetX = 0f
    private var dragStartOffsetY = 0f

    private val panelToScene = Matrix4f()
    private val previewFrame = RenderFrame(isPreview = true, viewToPreview = panelToScene)
    private val effectFrame = VfxDrawList()
    private var framedRoot: SceneObject? = null

    fun beginDrag(button: Int) {
        dragButton = button
        dragStartYaw = yaw
        dragStartPitch = pitch
        dragStartOffsetX = offsetX
        dragStartOffsetY = offsetY
    }

    fun drag(totalX: Float, totalY: Float) {
        if (dragButton == 1) {
            val scale = zoom.coerceAtLeast(0.0001f)
            offsetX = dragStartOffsetX + totalX / scale
            offsetY = dragStartOffsetY + totalY / scale
        } else {
            yaw = (dragStartYaw + totalX / 3f) % 360f
            pitch = (dragStartPitch + totalY / 3f).coerceIn(-89f, 89f)
        }
    }

    fun zoomBy(scrollY: Float) {
        zoom = (zoom * exp(scrollY * 0.14f)).coerceIn(0.03f, 8f)
    }

    fun render(root: SceneObject, rect: UiRect, stack: PoseStack) {
        if (root.isRemoved || root.scene.isClosed) return
        val context = root.scene.context as? ClientSceneContext ?: return
        root.ensureModelsReady()
        context.vfx?.updatePreview(null, null)

        if (framedRoot !== root) {
            framedRoot = root
            frameBounds(root)
        }

        GL33.glDepthFunc(GL33.GL_LEQUAL)
        val centerX = rect.x + rect.width / 2f
        val centerY = rect.y + rect.height / 2f
        val scale = min(rect.width, rect.height) * zoom

        stack.translate(centerX + offsetX * zoom, centerY + offsetY * zoom, 0f)
        stack.scale(scale, -scale, scale)
        stack.mulPose(Quaternionf().rotateX(pitch * Mth.DEG_TO_RAD))
        stack.mulPose(Quaternionf().rotateY((yaw + 180f) * Mth.DEG_TO_RAD))

        RenderSystem.setShaderLights(PREVIEW_LIGHT_0, PREVIEW_LIGHT_1)
        val bufferSource = Minecraft.getInstance().renderBuffers().bufferSource()
        val sceneToPanel = Matrix4f(stack.last().pose())
        panelToScene.set(sceneToPanel).invert()

        previewFrame.clear()
        try {
            drawFloorAndAxes(bufferSource, stack)
            context.collect(previewFrame, sceneToPanel, LightTexture.FULL_BRIGHT)
            val opaqueView = RenderView(
                modelView = Matrix4f(RenderSystem.getModelViewMatrix()),
                projection = Matrix4f(RenderSystem.getProjectionMatrix()),
                isPreview = true,
            )
            previewFrame.execute(opaqueView) { it == RenderPasses.OPAQUE }
            bufferSource.endBatch()

            val decals = previewFrame.decalsOrNull()?.draws.orEmpty()
            if (decals.isNotEmpty()) {
                val decalView = VfxView.ofCamera(
                    Matrix4f(RenderSystem.getModelViewMatrix()),
                    Matrix4f(RenderSystem.getProjectionMatrix()),
                    TickHandler.gameTime / PREVIEW_TICKS_PER_SECOND,
                    DecalGround.floor(Matrix4f(sceneToPanel).invert()),
                )
                DecalRenderer.render(decals, decalView)
            }

            previewFrame.meshesOrNull()?.draws?.let(effectFrame.meshes::addAll)
            previewFrame.vfxOrNull()?.bindings?.forEach { binding ->
                binding.instance.collect(effectFrame, binding.placement.mulLocal(panelToScene))
            }
            val remainingPasses = previewFrame.activePasses(isPreview = true) { it.order > RenderPasses.OPAQUE.order }
            if (!effectFrame.isEmpty || remainingPasses.isNotEmpty()) {
                val modelView = RenderSystem.getModelViewStack()
                modelView.pushMatrix()
                modelView.mul(sceneToPanel)
                RenderSystem.applyModelViewMatrix()
                try {
                    val mv = Matrix4f(modelView)
                    val proj = Matrix4f(RenderSystem.getProjectionMatrix())
                    val time = TickHandler.gameTime / PREVIEW_TICKS_PER_SECOND
                    val view = VfxView.ofCamera(mv, proj, time, DecalGround.floor())
                    if (!effectFrame.isEmpty) VfxFrameRenderer.renderInPanel(effectFrame, view)
                    previewFrame.execute(
                        RenderView(mv, proj, time, isPreview = true, viewToLocal = panelToScene).with(
                            VFX_VIEW_KEY,
                            view
                        ),
                    ) { it.order > RenderPasses.OPAQUE.order }
                } finally {
                    modelView.popMatrix()
                    RenderSystem.applyModelViewMatrix()
                }
            }
        } finally {
            previewFrame.clear()
            effectFrame.clear()
        }
    }

    private fun frameBounds(root: SceneObject) {
        val bounds = root.calculateBounds() ?: return
        val span = bounds.span.coerceAtLeast(1f)
        zoom = (0.65f / span).coerceIn(0.05f, 1.5f)
    }

    private fun drawFloorAndAxes(bufferSource: MultiBufferSource.BufferSource, stack: PoseStack) {
        val lines = DebugLines.batch(bufferSource, stack, DebugLines.PANEL_DEPTH)
        val r = PREVIEW_FLOOR_RADIUS.toFloat()
        for (i in -PREVIEW_FLOOR_RADIUS..PREVIEW_FLOOR_RADIUS) {
            val v = i.toFloat()
            if (i != 0) {
                lines.line(Vec3f(-r, 0f, v), Vec3f(r, 0f, v), FLOOR_GRID_COLOR)
                lines.line(Vec3f(v, 0f, -r), Vec3f(v, 0f, r), FLOOR_GRID_COLOR)
            }
        }
        lines.line(Vec3f(-r, 0f, 0f), Vec3f(0f, 0f, 0f), FLOOR_GRID_COLOR)
        lines.line(Vec3f(0f, 0f, -r), Vec3f(0f, 0f, 0f), FLOOR_GRID_COLOR)
        lines.line(Vec3f.ZERO, Vec3f(r, 0f, 0f), AXIS_X_COLOR)
        lines.line(Vec3f.ZERO, Vec3f(0f, 1.5f, 0f), AXIS_Y_COLOR)
        lines.line(Vec3f.ZERO, Vec3f(0f, 0f, r), AXIS_Z_COLOR)
        bufferSource.endBatch(DebugLines.PANEL_DEPTH)
    }
}

private fun UiCanvasDrawScope.drawBackdropGrid(state: PrefabPreviewState) {
    val width = size.width
    val height = size.height
    if (width <= 0f || height <= 0f) return

    val spacing = (PREVIEW_GRID_SPACING * state.zoom).coerceIn(8f, 512f)
    val paint = UiPaint.Color(PREVIEW_GRID_COLOR)

    var x = (state.offsetX * state.zoom + width / 2f).mod(spacing)
    while (x < width) {
        drawRect(UiRect(x, 0f, 1f, height), paint)
        x += spacing
    }

    var y = (state.offsetY * state.zoom + height / 2f).mod(spacing)
    while (y < height) {
        drawRect(UiRect(0f, y, width, 1f), paint)
        y += spacing
    }
}
