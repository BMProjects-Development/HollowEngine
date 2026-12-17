package ru.hollowhorizon.hollowengine.client.vfx.render

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import org.joml.Matrix4f
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.decals.DecalGround
import ru.hollowhorizon.hollowengine.client.decals.decalsOrNull
import ru.hollowhorizon.hollowengine.client.render.*
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.WorldCameraPreviewRenderer
import ru.hollowhorizon.hollowengine.client.utils.shouldOverrideShaders
import ru.hollowhorizon.hollowengine.client.vfx.VFX_VIEW_KEY
import ru.hollowhorizon.hollowengine.client.vfx.VfxPlayback
import ru.hollowhorizon.hollowengine.client.vfx.VfxScenes
import ru.hollowhorizon.hollowengine.client.vfx.vfxOrNull
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderLevelStageEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderStage

/**
 * Ticks and draws the effects and deferred passes of the world.
 */
@ClientOnly
object VfxWorldRenderer {
    /** The shader game time of the render system is the share of a day gone, and a day is this many seconds. */
    private const val SECONDS_PER_DAY = 1200f

    private val frame = VfxDrawList()
    private val activePasses = RenderFrame(isPreview = false)
    private val shake = FloatArray(3)
    private var buffers: ViewBuffers? = null

    internal fun release() {
        buffers?.close()
        buffers = null
        deferred = null
        frameView = null
        activePasses.clear()
        frame.clear()
    }

    /** The view of the frame, while its surfaces wait for the shader pack to finish. */
    private var deferred: RenderView? = null

    /** The view the effects of the frame were drawn with, which its post effects read the depth back with. */
    private var frameView: RenderView? = null

    @SubscribeEvent
    fun onRenderLevel(event: RenderLevelStageEvent) {
        when (event.stage) {
            RenderStage.AFTER_SKY -> {
                RenderFrames.clearWorld()
                if (!WorldCameraPreviewRenderer.isRendering) VfxScenes.current()?.update(event.camera.position)
            }

            RenderStage.AFTER_WEATHER -> drawEffects(event)
            else -> Unit
        }
    }

    /** Before the overlays of the level, so that a gizmo or a selection outline stays readable. */
    @SubscribeEvent(10)
    fun onLevelDone(event: RenderLevelStageEvent) {
        if (event.stage != RenderStage.AFTER_LEVEL || deferred != null) return
        val view = frameView ?: return
        if (activePasses.activePasses(isPreview = false) { it.order >= RenderPasses.POST.order }.isEmpty()) return
        activePasses.execute(view) { it.order >= RenderPasses.POST.order }
        activePasses.clear()
        frame.posts.clear()
    }

    /** The shader pack has written its final image; the surfaces that waited for it go on top. */
    fun onShaderPackFrameFinished() {
        val view = deferred ?: return
        deferred = null

        val main = Minecraft.getInstance().mainRenderTarget
        main.bindWrite(true)
        if (frame.readsScene || activePasses.requiresSceneCopy(isPreview = false)) {
            VfxSceneTextures.capture(main)
        }
        val stack = RenderSystem.getModelViewStack()
        val projection = Matrix4f(RenderSystem.getProjectionMatrix())
        val sorting = RenderSystem.getVertexSorting()
        val depthWrite = GL33.glGetBoolean(GL33.GL_DEPTH_WRITEMASK)
        stack.pushMatrix()
        try {
            stack.set(view.modelView)
            RenderSystem.applyModelViewMatrix()
            RenderSystem.setProjectionMatrix(Matrix4f(view.projection), sorting)
            activePasses.execute(view)
        } finally {
            stack.popMatrix()
            RenderSystem.applyModelViewMatrix()
            RenderSystem.setProjectionMatrix(projection, sorting)
            RenderSystem.depthMask(depthWrite)
            activePasses.clear()
            frame.posts.clear()
        }
    }

    @SubscribeEvent
    fun onCameraSetup(event: CameraSetupEvent) {
        event.pitch += shake[0]
        event.yaw += shake[1]
        event.roll += shake[2]
    }

    private fun drawEffects(event: RenderLevelStageEvent) {
        val camera = event.camera.position
        val scene = VfxScenes.current()
        val world = RenderFrames.world
        frame.clear()
        activePasses.clear()
        world.meshesOrNull()?.draws?.let(frame.meshes::addAll)
        world.decalsOrNull()?.draws?.let(frame.decals::addAll)
        val boundEntries = world.vfxOrNull()?.entries?.takeIf { it.isNotEmpty() }?.let(::ArrayList).orEmpty()
        activePasses.absorbCommandsFrom(world)
        world.clear()
        deferred = null
        frameView = null
        if (scene == null && boundEntries.isEmpty() && frame.decals.isEmpty() && frame.meshes.isEmpty() && activePasses.isEmpty) {
            if (!WorldCameraPreviewRenderer.isRendering) shake.fill(0f)
            return
        }

        val levelPose = event.poseStack.last().pose()
        scene?.forEachPlayback { playback ->
            playback.collectInWorld(frame, placeInWorld(playback, levelPose, camera.x, camera.y, camera.z), camera)
        }
        boundEntries.forEach { entry -> entry.behavior.collectInWorld(frame, entry.placement, camera) }
        if (!WorldCameraPreviewRenderer.isRendering) frame.shake.copyInto(shake)
        if (frame.isEmpty && activePasses.isEmpty) return

        val time = RenderSystem.getShaderGameTime() * SECONDS_PER_DAY
        val modelView = Matrix4f(RenderSystem.getModelViewMatrix())
        val projection = Matrix4f(RenderSystem.getProjectionMatrix())
        val vfxView = VfxView.ofCamera(modelView, projection, time, DecalGround.world(camera))
        val main = Minecraft.getInstance().mainRenderTarget
        val immediate = buffers ?: ViewBuffers().also { buffers = it }
        val view = RenderView(
            modelView = modelView,
            projection = projection,
            timeSeconds = time,
            isPreview = false,
            target = main,
        ).with(VFX_VIEW_KEY, vfxView).with(VIEW_BUFFERS, immediate.source)
        VfxFrameRenderer.submitPasses(activePasses, frame, main)
        frameView = view
        val depthWrite = GL33.glGetBoolean(GL33.GL_DEPTH_WRITEMASK)
        try {
            if (shouldOverrideShaders()) {
                VfxFrameRenderer.renderModels(frame.models)
                deferred = view
            } else {
                VfxFrameRenderer.renderModels(frame.models)
                val nonPost: (RenderPass) -> Boolean = { it.order < RenderPasses.POST.order }
                if (frame.readsScene || activePasses.requiresSceneCopy(isPreview = false, filter = nonPost)) {
                    VfxSceneTextures.capture(main)
                }
                activePasses.execute(view, nonPost)
            }
        } finally {
            RenderSystem.depthMask(depthWrite)
        }
    }

    private fun placeInWorld(
        playback: VfxPlayback,
        levelPose: Matrix4f,
        cameraX: Double,
        cameraY: Double,
        cameraZ: Double,
    ): Matrix4f = Matrix4f(levelPose).translate(
        (playback.position.x - cameraX).toFloat(),
        (playback.position.y - cameraY).toFloat(),
        (playback.position.z - cameraZ).toFloat(),
    )
}
