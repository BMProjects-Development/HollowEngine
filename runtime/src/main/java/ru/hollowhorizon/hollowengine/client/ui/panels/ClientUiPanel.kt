package ru.hollowhorizon.hollowengine.client.ui.panels

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.LightTexture
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import org.joml.Matrix4f
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.RenderManager
import ru.hollowhorizon.hollowengine.client.render.RenderPasses
import ru.hollowhorizon.hollowengine.client.render.buffers
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.WorldCameraPreviewRenderer
import ru.hollowhorizon.hollowengine.client.ui.scene.HudCamera
import ru.hollowhorizon.hollowengine.client.ui.scene.routeSceneUiEvent
import ru.hollowhorizon.hollowengine.client.utils.math.asMatrix4f
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.UiDefinitionRegistry
import ru.hollowhorizon.hollowengine.common.ui.UiPanelDefinition
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanel
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.BoundsBuilder
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.*

internal class ClientUiPanel : UiPanel(), Renderable, Bounded {
    private var current: UiPanelInstance? = null
    private var definition: UiPanelDefinition? = null
    private var content: UiSurface? = null
    private var host: Entity? = null

    override val hasDraws get() = isActive && (usesScript || resolveSurface()?.resolution?.valid() == true)

    private fun script() = if (usesScript) ResourceLocation.tryParse(panel)?.let(UiDefinitionRegistry::panel) else null

    private fun instance(
        script: UiPanelDefinition?, surface: UiSurface?, size: SurfaceResolution, entity: Entity?,
    ): UiPanelInstance? {
        val existing = current
        if (existing != null && definition === script && content === surface && host === entity && existing.size == size) return existing
        drop()
        val instance = when {
            script != null && entity != null -> UiPanelInstance(script, entity)
            surface != null -> UiPanelInstance(surface, size, 1, componentId.toString(), true) { event ->
                routeSceneUiEvent(this, event)
            }

            else -> return null
        }
        definition = script
        content = surface
        host = entity
        current = instance
        UiPanels.add(instance)
        return instance
    }

    override fun onDisable() = drop()

    private fun drop() {
        val previous = current ?: return
        current = null
        content = null
        definition = null
        host = null
        UiPanels.remove(previous)
        previous.close()
    }

    override fun includeBounds(owner: SceneObject, builder: BoundsBuilder) {
        if (!isActive) return
        val size = script()?.let { SurfaceResolution(it.width, it.height) } ?: resolveSurface()?.resolution ?: return
        if (!owner.isVisible || !owner.isActive) return
        val w = width * 0.5f
        val h = size.panelHeight(width) * 0.5f
        if (h <= 0f || !h.isFinite()) return
        builder.include(Bounds3f(Vec3f(-w, -h, -0.05f), Vec3f(w, h, 0.05f)), owner.worldTransform)
    }

    override fun collect(owner: SceneObject, id: UUID, frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        if (!isActive || !owner.isActive || !owner.isVisible || !RenderSystem.isOnRenderThread() || RenderManager.isShadowPass) return
        val script = script()
        val surface = resolveSurface()
        val size = script?.let { SurfaceResolution(it.width, it.height) } ?: surface?.resolution ?: return drop()
        val height = size.panelHeight(width)
        if (height <= 0f || !height.isFinite()) return
        val placement = Matrix4f(sceneToView).mul(owner.worldTransform.asMatrix4f()).scale(width, height, 1f)
        if (!placement.isFinite || placement.determinant() == 0f) return
        val world = !frame.isPreview && RenderManager.isWorldPass
        val main = world && !WorldCameraPreviewRenderer.isRendering
        val client = Minecraft.getInstance()
        val camera = client.gameRenderer.mainCamera
        val viewer = client.cameraEntity
        val weight = if (world && viewer != null && influence != ViewInfluence.Unrestricted) {
            val point = owner.worldPoint()
            influence.visibility(viewer, camera.position, point) {
                HudCamera.inView(RenderSystem.getProjectionMatrix(), RenderSystem.getModelViewMatrix(), placement)
            }
        } else 1f
        if (weight <= 0f) return
        val texture = if (surface != null && !interactive) {
            drop()
            SceneUiImages.image(surface, SceneImageRequest(size))
        } else {
            val entity = owner.scene.extensionOrNull<Entity>() ?: client.player
            val panel = instance(script, surface, size, entity) ?: return
            val image = panel.render(TickHandler.renderFrame, System.nanoTime()) ?: return
            if (main && owner.scene.extensionOrNull<Entity>()?.level() === client.level) {
                panel.seenFrame = TickHandler.renderFrame
                panel.reach = this.reach
                panel.interactive = this.interactive
                panel.doubleSided = this.doubleSided
                panel.origin = camera.position
                panel.worldPlacement = Matrix4f(placement)
            }
            image
        } ?: return
        frame.viewToPreview?.let { placement.mulLocal(it) }
        val brightness = if (this.emissive) LightTexture.FULL_BRIGHT else light
        val doubleSided = this.doubleSided
        val opaque = script != null && weight == 1f
        val pass = if (opaque) RenderPasses.SURFACE else RenderPasses.TRANSLUCENT
        frame.submit(pass) { draw(it.buffers, placement, texture, brightness, doubleSided, weight, opaque) }
    }

    private fun draw(
        buffers: MultiBufferSource.BufferSource, matrix: Matrix4f, texture: ResourceLocation,
        light: Int, both: Boolean, alpha: Float, opaque: Boolean,
    ) {
        val pose = PoseStack()
        pose.mulPose(matrix)
        val entry = pose.last()
        val renderType = if (opaque) RenderType.entitySolid(texture) else RenderType.entityTranslucentCull(texture)
        val buffer = buffers.getBuffer(renderType)
        val mirrored = matrix.determinant3x3() < 0f
        fun face(sign: Float) {
            fun corner(x: Float, y: Float, u: Float, v: Float) {
                buffer.addVertex(entry, sign * x, y, 0f).setColor(255, 255, 255, (255f * alpha).toInt()).setUv(u, v)
                    .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(entry, 0f, 0f, sign)
            }

            val start = if (mirrored) 0.5f else -0.5f
            corner(start, -0.5f, start + 0.5f, 1f)
            corner(-start, -0.5f, 0.5f - start, 1f)
            corner(-start, 0.5f, 0.5f - start, 0f)
            corner(start, 0.5f, start + 0.5f, 0f)
        }
        face(1f)
        if (both) face(-1f)
        buffers.endBatch(renderType)
    }
}

internal fun SceneObject.uiPanels(): List<ClientUiPanel> = componentsOfType<ClientUiPanel>().filter { it.isActive }
