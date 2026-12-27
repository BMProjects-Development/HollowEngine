package ru.hollowhorizon.hollowengine.client.ui.ide.preview

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mojang.blaze3d.pipeline.TextureTarget
import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.VertexSorting
import it.unimi.dsi.fastutil.objects.ObjectArrayList
import net.minecraft.client.Camera
import net.minecraft.client.DeltaTracker
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher
import net.minecraft.world.entity.Entity
import net.minecraft.core.BlockPos
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL30
import ru.hollowhorizon.hollowengine.bridge.client.CameraTransforms
import ru.hollowhorizon.hollowengine.bridge.client.WorldPreviewTargets
import ru.hollowhorizon.hollowengine.bridge.mixins.client.CameraInvoker
import ru.hollowhorizon.hollowengine.bridge.mixins.client.LevelRendererInvoker
import ru.hollowhorizon.hollowengine.bridge.mixins.client.LightTextureAccessor
import ru.hollowhorizon.hollowengine.client.camera.CameraContext
import ru.hollowhorizon.hollowengine.client.camera.CameraTransform
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.scene.presentationTime
import ru.hollowhorizon.hollowengine.client.render.WorldView
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.ui.PipelinedUiFrameBuilder
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOverlay
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeScale
import ru.hollowhorizon.hollowengine.common.network.CAMERA_CHUNK_RADIUS
import ru.hollowhorizon.hollowengine.common.utils.ModList
import ru.hollowhorizon.hollowengine.fabric.internal.rendering.IrisPreviewPipeline
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.roundToInt

/** Forward depth in blocks, shared by projection and cursor picking. */
internal val Minecraft.previewFarPlane: Float get() = gameRenderer.depthFar.coerceAtLeast(1f)

internal object WorldCameraPreviewRenderer {
    private val views = CopyOnWriteArraySet<WorldPreviewView>()
    private val resources = LinkedHashMap<WorldPreviewView, ViewResources>()
    private val camera = Camera()
    private val chunkStreaming = WorldPreviewChunkStreaming()
    private val playerSections = ObjectArrayList<SectionRenderDispatcher.RenderSection>()
    private val sodium by lazy { ModList.isLoaded("sodium") }
    var activeCamera: Camera? = null
        private set
    var isRendering: Boolean = false
        private set
    var status by mutableStateOf(WorldCameraPreviewStatus.NO_WORLD)
        private set

    internal class Image(val target: TextureTarget, val projection: Matrix4f, val camera: CameraTransform)

    internal fun image(view: WorldPreviewView): Image? =
        if (view.texture == 0) null else resources[view]?.image

    fun add(view: WorldPreviewView) {
        views += view
    }

    fun remove(view: WorldPreviewView) {
        views -= view
        view.texture = 0
    }

    fun invalidateShaderPipelines() {
        resources.values.forEach {
            it.world.releaseSnapshots()
            it.shader.close()
        }
    }

    fun markSectionDirty(x: Int, y: Int, z: Int, immediate: Boolean) {
        resources.values.forEach { it.targets.terrain()?.setDirty(x, y, z, immediate) }
    }

    fun release(minecraft: Minecraft) {
        SceneCameraImages.close()
        chunkStreaming.stop(minecraft)
        for ((view, resources) in resources) {
            view.texture = 0
            view.guide = null
            resources.close()
        }
        resources.clear()
        camera.reset()
    }

    fun drawGuides(camera: Camera, projection: Matrix4f) {
        if (views.isEmpty() || !HollowIdeOverlay.showsEditorSurfaces()) return
        drawWorldCameraGuides(camera, projection, views.mapNotNull { it.guide })
    }

    fun entityBuffers(entity: Entity, partialTick: Float, buffers: MultiBufferSource): MultiBufferSource =
        activeCamera?.let { fadeIntersectingEntity(it.position, entity, partialTick, buffers) } ?: buffers

    fun entityOpacity(entity: Entity, partialTick: Float): Float =
        activeCamera?.let { previewEntityOpacity(it.position, entity, partialTick) } ?: 1f

    fun beginFrame(minecraft: Minecraft) {
        if (SceneCameraImages.pendingEditorView || views.any { it.editorChunks }) {
            PipelinedUiFrameBuilder.awaitPendingBuilds()
        }
        SceneCameraImages.beginFrame(minecraft.level)
        if (views.isEmpty() && resources.isEmpty() && !SceneCameraImages.pending) return
        status = when {
            minecraft.level == null -> WorldCameraPreviewStatus.NO_WORLD
            else -> WorldCameraPreviewStatus.READY
        }
        val enabled = status == WorldCameraPreviewStatus.READY
        val editor = HollowIdeOverlay.showsEditorSurfaces()
        val iterator = resources.iterator()
        while (iterator.hasNext()) {
            val (view, resources) = iterator.next()
            if (enabled && (view.output || editor) && view in views) continue
            view.texture = 0
            view.guide = null
            resources.close()
            iterator.remove()
        }
        if (!enabled || views.isEmpty() && !SceneCameraImages.pending) {
            chunkStreaming.update(minecraft, emptyList())
            camera.reset()
        }
    }

    fun render(minecraft: Minecraft, delta: DeltaTracker) {
        SceneCameraImages.prepareWorld(minecraft.level)
        if (views.isEmpty() && resources.isEmpty()) return
        val editor = HollowIdeOverlay.showsEditorSurfaces()
        if (views.none { it.output || editor }) {
            chunkStreaming.update(minecraft, emptyList())
            return
        }
        val level = minecraft.level ?: return
        val player = minecraft.player ?: return
        val main = minecraft.mainRenderTarget
        val renderer = minecraft.gameRenderer
        val levelRenderer = minecraft.levelRenderer
        val levelRendererAccess = levelRenderer as LevelRendererInvoker
        val visibleSections = levelRendererAccess.`hollowengine$getVisibleSections`()
        val dispatcher = levelRendererAccess.`hollowengine$getSectionRenderDispatcher`()
        val previewDistance = minOf(CAMERA_CHUNK_RADIUS, minecraft.options.effectiveRenderDistance)
        val light = renderer.lightTexture()
        val lightState = light as LightTextureAccessor
        val partialTick = delta.getGameTimeDeltaPartialTick(true)
        val depthWrite = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK)
        val readFramebuffer = GL30.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING)
        val previousProjection = Matrix4f(RenderSystem.getProjectionMatrix())
        val sorting = RenderSystem.getVertexSorting()
        val centers = LinkedHashSet<ChunkPos>()

        var renderedTerrain = false
        isRendering = true
        try {
            for (view in views) {
                if (!view.output && !editor) continue
                val bounds = view.bounds ?: continue
                if (bounds.width <= 0f || bounds.height <= 0f) continue
                // Iris's final pass leaves depth writes off. The next view must be able to clear its depth buffers.
                RenderSystem.depthMask(true)
                val scale = if (view.output) 1f else HollowIdeScale.factor()
                val width = (bounds.width * scale).roundToInt().coerceAtLeast(1)
                val height = (bounds.height * scale).roundToInt().coerceAtLeast(1)
                val frame = view.frame()
                val terrain = frame.visibility.world
                if (view.prepareOnly && !terrain) continue
                val pose = frame.pose
                val aspect = width.toFloat() / height
                view.guide = frame.cameraPath?.let { WorldCameraGuide(pose, aspect, it) }
                val lens = frame.lens ?: CameraLens(pose.fov, NEAR_PLANE, minecraft.previewFarPlane, aspect)
                val resources = resources.getOrPut(view) { ViewResources(view, width, height) }
                val targets = resources.targets
                val shader = resources.shader
                resources.resize(width, height)
                if (view.prepareOnly) {
                    if (editor && view.editorChunks) frame.worldEye?.let {
                        centers.add(ChunkPos(BlockPos.containing(it.x, it.y, it.z)))
                    }
                    targets.bind()
                    try {
                        shader.prepare(targets.target())
                    } finally {
                        targets.unbind()
                    }
                    continue
                }
                val origin = frame.worldEye?.let { Vec3(it.x, it.y, it.z) } ?: pose.position.let {
                    Vec3(it.x.toDouble(), it.y.toDouble(), it.z.toDouble())
                }
                val source = CameraTransform(origin, pose.rotation, lens.fov)
                val world = resources.world
                val time = frame.camera?.scene?.presentationTime ?: TickHandler.gameTime / 20f
                val context = CameraContext(world.id, source, level, player, time, partialTick, lens.aspect, frame.camera)
                if (terrain && !sodium && dispatcher != null) targets.updateTerrain(level, dispatcher, previewDistance)
                WorldViews.withView(world, frame.visibility) {
                    val resolved = world.effects.prepare(context)
                    val projection = lens.copy(fov = resolved.fov).projection()
                    val restoreEnvironment = frame.environment?.apply(level)
                    minecraft.profiler.push("ide_camera_preview")
                    try {
                        prepareCamera(level, player, partialTick, resolved)
                        if (editor && view.editorChunks) centers.add(ChunkPos(camera.blockPosition))
                        activeCamera = camera
                        targets.bind()
                        if (terrain) shader.bind(main, targets.target())
                        if (restoreEnvironment != null) lightState.`hollowengine$setDirty`(true)
                        light.updateLightTexture(partialTick)
                        val viewMatrix = Matrix4f().rotation(camera.rotation().conjugate(Quaternionf()))
                        RenderSystem.setProjectionMatrix(projection, VertexSorting.DISTANCE_TO_ORIGIN)
                        targets.target().bindWrite(true)
                        if (terrain) {
                            if (!renderedTerrain) {
                                playerSections.addAll(visibleSections)
                                renderedTerrain = true
                            }
                            if (sodium) levelRenderer.needsUpdate()
                            levelRenderer.prepareCullFrustum(camera.position, viewMatrix, projection)
                            levelRenderer.renderLevel(delta, false, camera, renderer, light, viewMatrix, projection)
                            shader.finish()
                        } else {
                            resources.isolated().draw(level, camera, delta, viewMatrix, projection)
                        }
                        if (view in views) {
                            resources.image = Image(targets.target(), projection, resolved)
                            view.texture = targets.target().colorTextureId
                        }
                    } finally {
                        try {
                            if (terrain) shader.unbind()
                        } finally {
                            targets.unbind()
                            activeCamera = null
                            minecraft.profiler.pop()
                            if (restoreEnvironment != null) {
                                restoreEnvironment()
                                lightState.`hollowengine$setDirty`(true)
                            }
                        }
                    }
                }
            }
        } finally {
            if (renderedTerrain) {
                visibleSections.clear()
                visibleSections.addAll(playerSections)
                playerSections.clear()
                if (sodium) levelRenderer.needsUpdate()
            }
            RenderSystem.setProjectionMatrix(previousProjection, sorting)
            main.bindWrite(true)
            GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFramebuffer)
            RenderSystem.depthMask(depthWrite)
            isRendering = false
        }
        chunkStreaming.update(minecraft, centers)
    }

    private fun prepareCamera(level: ClientLevel, player: Entity, partialTick: Float, pose: CameraTransform) {
        val eye = pose.eye
        camera.setup(level, player, false, false, partialTick)
        val accessor = camera as CameraInvoker
        accessor.`hollowengine$setDetached`(true)
        accessor.`hollowcore$setPosition`(eye.x, eye.y, eye.z)
        CameraTransforms.setRotation(camera, pose.rotation.y, pose.rotation.x, pose.rotation.z)
    }

    private class ViewResources(view: WorldPreviewView, width: Int, height: Int) : AutoCloseable {
        val world = WorldView(view.context)
        val targets = WorldPreviewTargets(width, height)
        val shader = IrisPreviewPipeline()
        var image: Image? = null
        private var isolated: IsolatedCameraPass? = null
        fun isolated() = isolated ?: IsolatedCameraPass(world).also { isolated = it }

        fun resize(width: Int, height: Int) {
            val target = targets.target()
            if (target.width == width && target.height == height) return
            image = null
            world.releaseSnapshots()
            targets.resize(width, height)
        }

        override fun close() {
            isolated?.close()
            world.close()
            shader.close()
            targets.close()
        }
    }

    private const val NEAR_PLANE = 0.05f
}
