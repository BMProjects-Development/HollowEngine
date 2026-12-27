package ru.hollowhorizon.hollowengine.client.ui.widgets

import com.mojang.blaze3d.pipeline.TextureTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.*
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.GameRenderer
import net.minecraft.client.renderer.LightTexture
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Vector3f
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.camera.CameraContext
import ru.hollowhorizon.hollowengine.client.camera.CameraTransform
import ru.hollowhorizon.hollowengine.client.decals.DecalDraw
import ru.hollowhorizon.hollowengine.client.decals.DecalGround
import ru.hollowhorizon.hollowengine.client.decals.DecalRenderer
import ru.hollowhorizon.hollowengine.client.decals.decalsOrNull
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.MODEL_RENDER_PARAMS_KEY
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.ModelRenderParams
import ru.hollowhorizon.hollowengine.client.render.*
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLights
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.ensureModelsReady
import ru.hollowhorizon.hollowengine.client.scene.presentationTime
import ru.hollowhorizon.hollowengine.client.sounds.sounds
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animator.AnimatorColors
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.SceneCameraFrame
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.SceneWorldPreview
import ru.hollowhorizon.hollowengine.client.ui.render.canvasPixelSize
import ru.hollowhorizon.hollowengine.client.ui.render.withOwnRenderTarget
import ru.hollowhorizon.hollowengine.client.vfx.VFX_VIEW_KEY
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSceneView
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.client.vfx.render.*
import ru.hollowhorizon.hollowengine.client.vfx.SceneVfxEffects
import ru.hollowhorizon.hollowengine.common.scene.LocalSceneScope
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.client.vfx.vfxOrNull
import ru.hollowhorizon.hollowengine.common.colliders.placeSceneColliders
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.calculateBounds
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

/**
 * Shared offscreen 3D viewport renderer for scenes, VFX, models, and animations: renders a scene
 * hierarchy (models, meshes, decals, bounds, debug overlays) and standalone VFX components
 * into an offscreen [TextureTarget] with full post-processing support.
 */
internal class SceneViewportRenderer {
    private var target: TextureTarget? = null
    private var viewportBuffers: ViewBuffers? = null
    private val renderFrame = RenderFrame(isPreview = true, worldGeometry = true)
    private val vfxFrame = VfxDrawList()
    private val started = System.nanoTime()

    private val localView = WorldView(WorldViewContext())
    var texture = 0
        private set

    fun render(
        viewport: SceneViewportState,
        sceneRoot: SceneObject?,
        externalVfxUpdate: Boolean,
        rect: UiRect,
        stack: PoseStack,
        local: UiSceneView? = null,
        world: SceneWorldPreview? = null,
        guides: Boolean = true,
        camera: SceneCameraFrame? = null,
    ) {
        val size = camera?.size?.let { it.width to it.height } ?: canvasPixelSize(rect, stack, MAX_SIZE) ?: return
        if (local == null) viewport.tickAutoRotate()

        withLocalTarget {
            val offscreen = targetOf(size.first, size.second)
            texture = offscreen.colorTextureId
            RenderSystem.colorMask(true, true, true, true)
            RenderSystem.depthMask(true)
            if (local?.transparent == true) offscreen.setClearColor(0f, 0f, 0f, 0f)
            else offscreen.setClearColor(Background.r, Background.g, Background.b, 1f)
            offscreen.clear(Minecraft.ON_OSX)
            offscreen.bindWrite(true)

            RenderSystem.depthFunc(GL33.GL_LEQUAL)
            val worldProjection = world?.copyTo(offscreen)
            renderFrame.clear()
            vfxFrame.clear()
            val baseView = if (worldProjection != null) world.localView else camera?.view ?: local?.viewMatrix() ?: viewport.viewMatrix()
            val time = if (local == null) (System.nanoTime() - started) / NANOS_PER_SECOND
            else TickHandler.gameTime / TICKS_PER_SECOND
            val space = sceneRoot?.takeUnless { it.isRemoved || it.scene.isClosed }?.childScope as? LocalSceneScope
            val resolved = if (worldProjection == null && sceneRoot != null && !sceneRoot.isRemoved && !sceneRoot.scene.isClosed) {
                val source = CameraTransform.local(baseView, camera?.lens?.fov ?: local?.fov ?: SceneViewportFieldOfView)
                val effects = if (space == null) sceneRoot.scene.vfxEffects else space.extensionOrNull(SceneVfxEffects::class)
                if (local == null) {
                    sceneRoot.ensureModelsReady()
                    if (externalVfxUpdate && space == null) {
                        effects?.setCamera(source.eye)
                        if (effects != null && !effects.timelineDriven) effects.updateFrame()
                    } else effects?.updatePreview(viewport.effectClock?.invoke(), source.eye)
                }
                val context = CameraContext(localView.id, source, null, Minecraft.getInstance().player,
                    sceneRoot.scene.presentationTime ?: effects?.time ?: time, TickHandler.partialTick,
                    size.first.toFloat() / size.second, camera?.camera)
                CameraEffects(context, vfxFrame.posts).local(effects, sceneRoot).takeUnless { it == source }
            } else null
            val view = resolved?.localView() ?: baseView
            val fov = resolved?.fov ?: camera?.lens?.fov ?: local?.fov ?: SceneViewportFieldOfView
            val projection = worldProjection ?: camera?.lens?.copy(fov = fov)?.projection()
                ?: viewport.perspective(size.first.toFloat(), size.second.toFloat(), fov)
            RenderSystem.setProjectionMatrix(projection, VertexSorting.DISTANCE_TO_ORIGIN)
            RenderSystem.getModelViewStack().set(view)
            RenderSystem.applyModelViewMatrix()
            RenderSystem.setShaderLights(PREVIEW_LIGHT_0, PREVIEW_LIGHT_1)

            val buffers = (viewportBuffers ?: ViewBuffers().also { viewportBuffers = it }).source
            val eye = view.originAffine(Vector3f())
            val vfxView = VfxView(
                modelView = view,
                projection = projection,
                right = Vector3f(view.m00(), view.m10(), view.m20()),
                up = Vector3f(view.m01(), view.m11(), view.m21()),
                eye = eye,
                time = time,
                decalGround = DecalGround.floor(),
            )

            val localScene = sceneRoot?.takeIf { worldProjection == null && !it.isRemoved }?.scene
            val lights = SceneLights.preview(localScene, space, eye, view, projection)
            try {
                if (guides && local == null && viewport.showFloor) {
                    drawFloor(DebugLines.batch(buffers, PoseStack(), DebugLines.PANEL_DEPTH))
                    buffers.endBatch(DebugLines.PANEL_DEPTH)
                }
                if (guides) viewport.debugBackdrop?.let { hook ->
                    hook(DebugLines.batch(buffers, PoseStack(), DebugLines.PANEL_DEPTH))
                    buffers.endBatch(DebugLines.PANEL_DEPTH)
                }

                var sceneDecals: List<DecalDraw> = emptyList()
                if (sceneRoot != null && !sceneRoot.isRemoved && !sceneRoot.scene.isClosed) {
                    if (worldProjection != null) {
                        (sceneRoot.scene.context as? ClientSceneContext)?.sounds?.updateAudition(viewport.playsSounds)
                        if (guides) drawDebugOverlays(viewport, sceneRoot, buffers)
                        return@withLocalTarget
                    }
                    if (local == null) {
                        (sceneRoot.scene.context as? ClientSceneContext)?.sounds?.updateAudition(viewport.playsSounds)
                    }
                    if (space == null) sceneRoot.scene.collectDraws(renderFrame, Matrix4f(), LightTexture.FULL_BRIGHT)
                    else space.extensionOrNull(SceneRenderables::class)
                        ?.collect(renderFrame, Matrix4f(), LightTexture.FULL_BRIGHT)

                    val wireframe = guides && viewport.showWireframe
                    if (wireframe) GL33.glPolygonMode(GL33.GL_FRONT_AND_BACK, GL33.GL_LINE)
                    try {
                        val opaqueView = RenderView(
                            modelView = Matrix4f(view),
                            projection = Matrix4f(projection),
                            isPreview = true,
                            target = offscreen,
                        ).with(VIEW_BUFFERS, buffers)
                            .with(MODEL_RENDER_PARAMS_KEY, ModelRenderParams(wireframe = wireframe))
                        renderFrame.execute(opaqueView) { it == RenderPasses.OPAQUE }
                        buffers.endBatch()
                    } finally {
                        if (wireframe) GL33.glPolygonMode(GL33.GL_FRONT_AND_BACK, GL33.GL_FILL)
                    }

                    val collectedDecals = renderFrame.decalsOrNull()?.draws.orEmpty()
                    val overlayFilter = if (guides) viewport.decalOverlay else null
                    sceneDecals = if (overlayFilter == null) {
                        collectedDecals
                    } else {
                        collectedDecals + collectedDecals.filter { draw -> draw.key?.let(overlayFilter) == true }
                            .map(DecalDraw::asOverlay)
                    }

                    renderFrame.meshesOrNull()?.draws?.let(vfxFrame.meshes::addAll)
                    renderFrame.vfxOrNull()?.entries?.forEach { entry ->
                        entry.behavior.collect(vfxFrame, entry.placement)
                    }

                    if (guides && viewport.showBoundingBox) {
                        sceneRoot.calculateBounds(space)?.let { (minCorner, maxCorner) ->
                            OpenGLUtils.renderBoundingBox(
                                PoseStack(),
                                minCorner,
                                maxCorner,
                                Color.WHITE.withAlpha(0.75f),
                            )
                        }
                    }
                    if (guides && local == null) drawDebugOverlays(viewport, sceneRoot, buffers)
                }

                if (viewport.hasPreviewFloor && local == null && worldProjection == null &&
                    (vfxFrame.decals.isNotEmpty() || sceneDecals.isNotEmpty())
                ) drawFloorDepth()
                if (sceneDecals.isNotEmpty()) DecalRenderer.render(sceneDecals, vfxView)
                if (!vfxFrame.isEmpty) VfxFrameRenderer.render(vfxFrame, vfxView, offscreen)

                val remainingPasses =
                    renderFrame.activePasses(isPreview = true) { it.order > RenderPasses.OPAQUE.order }
                if (remainingPasses.isNotEmpty()) {
                    val sceneTime = TickHandler.gameTime / TICKS_PER_SECOND
                    renderFrame.execute(
                        RenderView(view, projection, sceneTime, isPreview = true, target = offscreen)
                            .with(VIEW_BUFFERS, buffers).with(VFX_VIEW_KEY, vfxView),
                    ) { it.order > RenderPasses.OPAQUE.order }
                }
                VfxPostProcessor.apply(vfxFrame.posts, offscreen, vfxView)
            } finally {
                lights.close()
                renderFrame.clear()
                vfxFrame.clear()
            }
        }
    }

    /** A panel and the main camera may render different sizes in the same frame. */
    private fun withLocalTarget(draw: () -> Unit) = WorldViews.withView(localView) { withOwnRenderTarget(draw) }

    private fun drawDebugOverlays(
        viewport: SceneViewportState,
        sceneRoot: SceneObject,
        buffers: MultiBufferSource.BufferSource,
    ) {
        val selected = viewport.selectedNode()
        if (viewport.showSkeleton) {
            val roots = viewport.skeletonRoots(sceneRoot)
            val shapes = DebugShapes.batch(buffers, PoseStack())
            for (root in roots) {
                val colors = SceneDebugOverlays.boneColors(root)
                val selectedBone = selected?.takeIf { it.scene === root.scene && it.modelSource != null }?.poseName
                DebugSkeletonRenderer.fill(root, shapes, selectedBone, colors::get)
            }
            buffers.endBatch(DebugShapes.PANEL)
            val lines = DebugLines.batch(buffers, PoseStack(), DebugLines.PANEL)
            for (root in roots) SceneDebugOverlays.ikOverlay(lines, root, selected?.takeIf { it.scene === root.scene })
            buffers.endBatch(DebugLines.PANEL)
        }
        if (viewport.showColliders) {
            val lines = DebugLines.batch(buffers, PoseStack(), DebugLines.PANEL)
            val selectedId = viewport.selectedComponentId()
            SceneDebugOverlays.colliders(lines, sceneRoot.placeSceneColliders(Mat4f.IDENTITY, Vec3.ZERO))
            SceneDebugOverlays.soundAreas(lines, sceneRoot, selectedId)
            SceneDebugOverlays.decalShapes(lines, sceneRoot, selectedId)
            buffers.endBatch(DebugLines.PANEL)
        }
        viewport.debugFill?.let { hook ->
            hook(DebugShapes.batch(buffers, PoseStack()))
            buffers.endBatch(DebugShapes.PANEL)
        }
        viewport.debugDraw?.let { hook ->
            hook(DebugLines.batch(buffers, PoseStack(), DebugLines.PANEL))
            buffers.endBatch(DebugLines.PANEL)
        }
    }

    private fun drawFloorDepth() {
        RenderSystem.colorMask(false, false, false, false)
        RenderSystem.enableDepthTest()
        RenderSystem.depthMask(true)
        RenderSystem.disableCull()
        RenderSystem.setShader(GameRenderer::getPositionShader)
        val builder = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION)
        builder.addVertex(-FLOOR_DEPTH_SIZE, 0f, -FLOOR_DEPTH_SIZE)
        builder.addVertex(-FLOOR_DEPTH_SIZE, 0f, FLOOR_DEPTH_SIZE)
        builder.addVertex(FLOOR_DEPTH_SIZE, 0f, FLOOR_DEPTH_SIZE)
        builder.addVertex(FLOOR_DEPTH_SIZE, 0f, -FLOOR_DEPTH_SIZE)
        BufferUploader.drawWithShader(builder.buildOrThrow())
        RenderSystem.enableCull()
        RenderSystem.colorMask(true, true, true, true)
    }

    fun close() {
        localView.close()
        localView.context.close()
        viewportBuffers?.close()
        viewportBuffers = null
        target?.destroyBuffers()
        target = null
        texture = 0
    }

    private fun targetOf(width: Int, height: Int): TextureTarget {
        val current = target
        if (current != null && current.width == width && current.height == height) return current
        if (current != null) localView.releaseSnapshots()
        current?.destroyBuffers()
        return TextureTarget(width, height, true, Minecraft.ON_OSX).also { target = it }
    }

    private fun drawFloor(lines: DebugLines.Batch) {
        val half = FLOOR_HALF_SIZE
        val radius = half.toFloat()
        for (step in -half..half) {
            val offset = step.toFloat()
            if (step != 0) {
                lines.line(Vec3f(-radius, 0f, offset), Vec3f(radius, 0f, offset), GRID_COLOR)
                lines.line(Vec3f(offset, 0f, -radius), Vec3f(offset, 0f, radius), GRID_COLOR)
            }
        }
        lines.line(Vec3f(-radius, 0f, 0f), Vec3f(0f, 0f, 0f), GRID_COLOR)
        lines.line(Vec3f(0f, 0f, -radius), Vec3f(0f, 0f, 0f), GRID_COLOR)
        lines.line(Vec3f.ZERO, Vec3f(radius, 0f, 0f), AXIS_X_COLOR)
        lines.line(Vec3f.ZERO, Vec3f(0f, 1.5f, 0f), AXIS_Y_COLOR)
        lines.line(Vec3f.ZERO, Vec3f(0f, 0f, radius), AXIS_Z_COLOR)
    }

    private companion object {
        const val FLOOR_DEPTH_SIZE = 256f
        val Background = AnimatorColors.Canvas
        const val MAX_SIZE = 8192
        const val NANOS_PER_SECOND = 1_000_000_000f
        const val TICKS_PER_SECOND = 20f
        const val FLOOR_HALF_SIZE = 6
        const val GRID_COLOR = 0x40AFC4E0
        const val AXIS_X_COLOR = 0xFFE05252.toInt()
        const val AXIS_Y_COLOR = 0xFF52C46B.toInt()
        const val AXIS_Z_COLOR = 0xFF4D8FE8.toInt()
        val PREVIEW_LIGHT_0 = Vector3f(0.2f, 1.0f, -0.7f).normalize()
        val PREVIEW_LIGHT_1 = Vector3f(-0.2f, -1.0f, 0.7f).normalize()
    }
}
