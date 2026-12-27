package ru.hollowhorizon.hollowengine.client.shadergraph

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.ShaderInstance
import org.joml.Matrix4f
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.render.SceneTextureCopy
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
    private var frame = -1L
    private val snapshot = SceneTextureCopy()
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
        snapshot.close()
        frame = -1L
        projectionRequested = false
        requested = 0
    }

    @SubscribeEvent(-100)
    fun afterWorld(event: RenderLevelStageEvent) {
        if (event.stage != RenderStage.AFTER_LEVEL || WorldCameraPreviewRenderer.isRendering || IrisHelper.isShadowRendering()) return
        val mask = requested
        requested = 0
        frame = -1L
        snapshot.invalidate()
        if (!projectionRequested && mask == 0) return
        projectionRequested = false
        projection.set(event.projectionMatrix)
        viewProjection.set(projection).mul(RenderSystem.getModelViewMatrix())
        inverse.set(viewProjection).invert()
        frame = TickHandler.renderFrame
        if (mask == 0 || shouldOverrideShaders()) return
        snapshot.capture(Minecraft.getInstance().mainRenderTarget, mask)
    }

    internal fun available(inputs: Set<ShaderInput>): Set<ShaderInput> {
        if (inputs.none { it in worldInputs || it == ShaderInput.NODE_POSITION }) return inputs
        val level = Minecraft.getInstance().level != null
        if (level) request(inputs)
        val current = level && frame == TickHandler.renderFrame
        return postInputs(
            inputs,
            color = current && snapshot.colorTexture != 0,
            depth = current && snapshot.depthTexture != 0,
            projection = current,
        )
    }

    internal fun bind(shader: ShaderInstance) {
        if (snapshot.colorTexture != 0) shader.setSampler("SceneColor", snapshot.colorTexture)
        if (snapshot.depthTexture != 0) shader.setSampler("SceneDepth", snapshot.depthTexture)
        shader.safeGetUniform("SceneProjMat").set(projection)
        shader.safeGetUniform("ViewProjMat").set(viewProjection)
        shader.safeGetUniform("InvViewProjMat").set(inverse)
        shader.safeGetUniform("ViewEye").set(0f, 0f, 0f)
    }
}
