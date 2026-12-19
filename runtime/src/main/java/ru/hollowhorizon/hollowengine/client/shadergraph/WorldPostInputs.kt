package ru.hollowhorizon.hollowengine.client.shadergraph

import com.mojang.blaze3d.pipeline.TextureTarget
import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.ShaderInstance
import org.joml.Matrix4f
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.WorldCameraPreviewRenderer
import ru.hollowhorizon.hollowengine.client.utils.shouldOverrideShaders
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderLevelStageEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderStage
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper

/** Captured before HUD composition, only while materials request world inputs. Render thread only. */
@ClientOnly
object WorldPostInputs {
    private var projectionRequested = false
    private var requested = 0
    private var captured = 0
    private var frame = -1L
    private var target: TextureTarget? = null
    private val projection = Matrix4f()
    private val viewProjection = Matrix4f()
    private val inverse = Matrix4f()

    internal val pending get() = projectionRequested || requested != 0

    internal fun request(inputs: Set<ShaderInput>) {
        if (ShaderInput.SCENE_COLOR in inputs) requested = requested or GL33.GL_COLOR_BUFFER_BIT
        if (ShaderInput.SCREEN_PROJECTION in inputs) projectionRequested = true
        if (inputs.any { it in depthInputs }) requested = requested or GL33.GL_DEPTH_BUFFER_BIT
    }

    fun clear() {
        target?.destroyBuffers()
        target = null
        frame = -1L
        captured = 0
        projectionRequested = false
        requested = 0
    }

    @SubscribeEvent(-100)
    fun afterWorld(event: RenderLevelStageEvent) {
        if (event.stage != RenderStage.AFTER_LEVEL || WorldCameraPreviewRenderer.isRendering || IrisHelper.isShadowRendering()) return
        val mask = requested
        requested = 0
        captured = 0
        if (!projectionRequested && mask == 0) return
        projectionRequested = false
        projection.set(event.projectionMatrix)
        viewProjection.set(projection).mul(RenderSystem.getModelViewMatrix())
        inverse.set(viewProjection).invert()
        frame = TickHandler.renderFrame
        if (mask == 0 || shouldOverrideShaders()) return
        val main = Minecraft.getInstance().mainRenderTarget
        val w = main.width
        val h = main.height
        if (w <= 0 || h <= 0) return
        val read = GL33.glGetInteger(GL33.GL_READ_FRAMEBUFFER_BINDING)
        val draw = GL33.glGetInteger(GL33.GL_DRAW_FRAMEBUFFER_BINDING)
        val scissor = GL33.glIsEnabled(GL33.GL_SCISSOR_TEST)
        try {
            val copy = target?.takeIf { it.width == w && it.height == h } ?: run {
                target?.destroyBuffers()
                TextureTarget(w, h, true, Minecraft.ON_OSX).also { target = it }
            }
            if (scissor) GL33.glDisable(GL33.GL_SCISSOR_TEST)
            GlStateManager._glBindFramebuffer(GL33.GL_READ_FRAMEBUFFER, main.frameBufferId)
            GlStateManager._glBindFramebuffer(GL33.GL_DRAW_FRAMEBUFFER, copy.frameBufferId)
            GL33.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, mask, GL33.GL_NEAREST)
            captured = mask
        } finally {
            GlStateManager._glBindFramebuffer(GL33.GL_READ_FRAMEBUFFER, read)
            GlStateManager._glBindFramebuffer(GL33.GL_DRAW_FRAMEBUFFER, draw)
            if (scissor) GL33.glEnable(GL33.GL_SCISSOR_TEST)
        }
    }

    internal fun available(inputs: Set<ShaderInput>): Set<ShaderInput> {
        if (inputs.none { it in worldInputs || it == ShaderInput.NODE_POSITION }) return inputs
        val mc = Minecraft.getInstance()
        val available = ShaderTarget.POST.inputs.toMutableSet()
        available.remove(ShaderInput.NODE_POSITION)
        if (mc.level == null) available.removeAll(worldInputs)
        else if (inputs.any { it in worldInputs }) {
            request(inputs)
            if (frame != TickHandler.renderFrame) available.remove(ShaderInput.SCREEN_PROJECTION)
            if (frame != TickHandler.renderFrame || captured and GL33.GL_COLOR_BUFFER_BIT == 0)
                available.remove(ShaderInput.SCENE_COLOR)
            if (frame != TickHandler.renderFrame || captured and GL33.GL_DEPTH_BUFFER_BIT == 0) {
                available.removeAll(depthInputs)
            }
        }
        return available
    }

    internal fun bind(shader: ShaderInstance) {
        target?.let { copy ->
            if (captured and GL33.GL_COLOR_BUFFER_BIT != 0) shader.setSampler("SceneColor", copy.colorTextureId)
            if (captured and GL33.GL_DEPTH_BUFFER_BIT != 0) shader.setSampler("SceneDepth", copy.depthTextureId)
        }
        shader.safeGetUniform("SceneProjMat").set(projection)
        shader.safeGetUniform("ViewProjMat").set(viewProjection)
        shader.safeGetUniform("InvViewProjMat").set(inverse)
        shader.safeGetUniform("ViewEye").set(0f, 0f, 0f)
    }
}
