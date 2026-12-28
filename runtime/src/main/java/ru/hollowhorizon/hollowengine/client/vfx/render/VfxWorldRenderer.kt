package ru.hollowhorizon.hollowengine.client.vfx.render

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.camera.CameraContext
import ru.hollowhorizon.hollowengine.client.camera.CameraTransform
import ru.hollowhorizon.hollowengine.client.scene.WorldSceneSystems
import ru.hollowhorizon.hollowengine.client.decals.DecalGround
import ru.hollowhorizon.hollowengine.client.decals.decalsOrNull
import ru.hollowhorizon.hollowengine.client.render.*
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
    fun prepareFrame(client: Minecraft, partialTick: Float) {
        val viewer = client.cameraEntity ?: client.player ?: return
        val eye = viewer.getEyePosition(partialTick)
        VfxScenes.current()?.update(eye)
        WorldSceneSystems.update(eye, partialTick)
    }

    @SubscribeEvent
    fun onRenderLevel(event: RenderLevelStageEvent) {
        if (RenderManager.isShadowPass) return
        val view = WorldViews.current
        when (event.stage) {
            RenderStage.AFTER_SKY -> view.frame.clear()

            RenderStage.AFTER_WEATHER -> view.effects.drawEffects(event.camera.position, event.poseStack.last().pose())
            else -> Unit
        }
    }

    @SubscribeEvent(10)
    fun onLevelDone(event: RenderLevelStageEvent) {
        if (event.stage == RenderStage.AFTER_LEVEL && !RenderManager.isShadowPass) WorldViews.current.effects.finish()
    }

    fun onShaderPackFrameFinished() = WorldViews.current.effects.onShaderPackFrameFinished()

}

private const val SECONDS_PER_DAY = 1200f

internal class WorldEffects(private val worldView: WorldView) : AutoCloseable {
    private val frame = VfxDrawList()
    private val activePasses = RenderFrame(isPreview = false)
    private val posts = mutableListOf<VfxPostDraw>()
    private var buffers: ViewBuffers? = null
    private val hdrTarget = VfxHdrTarget()

    override fun close() {
        hdrTarget.close()
        buffers?.close()
        buffers = null
        deferred = false
        frameView = null
        activePasses.clear()
        frame.clear()
        posts.clear()
    }

    private var deferred = false

    /** The view the effects of the frame were drawn with, which its post effects read the depth back with. */
    private var frameView: RenderView? = null

    /** Before the overlays of the level, so that a gizmo or a selection outline stays readable. */
    fun finish() {
        if (deferred) return
        val view = frameView ?: return
        frameView = null
        val target = checkNotNull(view.target)
        val post: (RenderPass) -> Boolean = { it.order >= RenderPasses.POST.order }
        try {
            if (activePasses.requiresSceneCopy(filter = post)) VfxSceneTextures.capture(target)
            VfxFrameRenderer.submitPosts(activePasses, frame, target)
            activePasses.execute(view, post)
        } finally {
            activePasses.clear()
            frame.posts.clear()
            worldView.sceneTextures.invalidate()
        }
    }

    private fun drawSurfaces(view: RenderView) {
        VfxFrameRenderer.submitPasses(activePasses, frame, view.target, includePost = false)
        val surfaces: (RenderPass) -> Boolean = { it.order < RenderPasses.POST.order }
        val mask = if (activePasses.requiresSceneCopy(filter = surfaces)) SceneTextureCopy.BOTH else frame.requiredSceneMask()
        VfxSceneTextures.prepare(checkNotNull(view.target), mask)
        activePasses.execute(view, surfaces)
    }

    /** Earlier commands and custom programs form an ordering boundary. Keep such batches together. */
    fun beforeBloom(color: Int, width: Int, height: Int, suspendQuad: (() -> Unit) -> Unit) {
        if (!deferred || !frame.hasSurfaces) return
        val render = frameView ?: return
        val target = render.target ?: return
        val view = render[VFX_VIEW_KEY] ?: return
        if (target.width != width || target.height != height || target.depthTextureId <= 0) return
        if (activePasses.activePasses { it.order <= RenderPasses.SURFACE.order }.isNotEmpty()) return
        if (!frame.supportsHdr()) return
        suspendQuad {
            hdrTarget.draw(color, target, frame.requiredSceneMask()) {
                val hdrView = VfxView(view.modelView, view.projection, view.right, view.up, view.eye, view.time,
                    view.decalGround, hdr = true)
                VfxFrameRenderer.drawGeometry(frame, hdrView)
                frame.meshes.clear()
                frame.ribbons.clear()
                frame.quads.clear()
            }
        }
    }

    /** The shader pack has written its final image; the surfaces that waited for it go on top. */
    fun onShaderPackFrameFinished() {
        if (!deferred) return
        val view = frameView ?: return
        deferred = false

        checkNotNull(view.target).bindWrite(true)
        val stack = RenderSystem.getModelViewStack()
        val projection = Matrix4f(RenderSystem.getProjectionMatrix())
        val sorting = RenderSystem.getVertexSorting()
        val depthWrite = GL33.glGetBoolean(GL33.GL_DEPTH_WRITEMASK)
        stack.pushMatrix()
        try {
            stack.set(view.modelView)
            RenderSystem.applyModelViewMatrix()
            RenderSystem.setProjectionMatrix(Matrix4f(view.projection), sorting)
            drawSurfaces(view)
            finish()
        } finally {
            stack.popMatrix()
            RenderSystem.applyModelViewMatrix()
            RenderSystem.setProjectionMatrix(projection, sorting)
            RenderSystem.depthMask(depthWrite)
        }
    }

    fun prepare(context: CameraContext): CameraTransform {
        posts.clear()
        return CameraEffects(context, posts).world(worldView)
    }

    fun drawEffects(camera: Vec3, levelPose: Matrix4f) {
        val world = worldView.frame
        val scene = VfxScenes.current()
        frame.clear()
        frame.posts.addAll(posts)
        posts.clear()
        activePasses.clear()
        world.meshesOrNull()?.draws?.let(frame.meshes::addAll)
        world.decalsOrNull()?.draws?.let(frame.decals::addAll)
        val boundEntries = world.vfxOrNull()?.entries?.takeIf { it.isNotEmpty() }?.let(::ArrayList).orEmpty()
        activePasses.absorbCommandsFrom(world)
        world.clear()
        deferred = false
        frameView = null
        scene?.forEachPlayback { playback ->
            if (!worldView.visibility.shows(playback.entity)) return@forEachPlayback
            playback.collectInWorld(frame, placeInWorld(playback, levelPose, camera.x, camera.y, camera.z), camera)
        }
        boundEntries.forEach { entry -> entry.behavior.collectInWorld(frame, entry.placement, camera) }
        val main = Minecraft.getInstance().mainRenderTarget
        if (frame.isEmpty && activePasses.isEmpty && !VfxGlow.pending(main)) return

        val time = RenderSystem.getShaderGameTime() * SECONDS_PER_DAY
        val modelView = Matrix4f(RenderSystem.getModelViewMatrix())
        val projection = Matrix4f(RenderSystem.getProjectionMatrix())
        val vfxView = VfxView.ofCamera(modelView, projection, time, DecalGround.world(camera))
        val immediate = buffers ?: ViewBuffers().also { buffers = it }
        val view = RenderView(
            modelView = modelView,
            projection = projection,
            timeSeconds = time,
            isPreview = false,
            target = main,
        ).with(VFX_VIEW_KEY, vfxView).with(VIEW_BUFFERS, immediate.source)
        frameView = view
        val depthWrite = GL33.glGetBoolean(GL33.GL_DEPTH_WRITEMASK)
        try {
            deferred = worldView.visibility.world && shouldOverrideShaders()
            VfxFrameRenderer.renderModels(frame.models)
            if (!deferred) drawSurfaces(view)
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
