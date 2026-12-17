package ru.hollowhorizon.hollowengine.client.ui.panels

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.RenderStateShard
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
import ru.hollowhorizon.hollowengine.client.ui.render.UiPanelView
import ru.hollowhorizon.hollowengine.client.ui.scene.HudCamera
import ru.hollowhorizon.hollowengine.client.ui.scene.routeSceneUiEvent
import ru.hollowhorizon.hollowengine.client.utils.math.asMatrix4f
import ru.hollowhorizon.hollowengine.common.registry.ModShaders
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
    private var unlit: UnlitPanel? = null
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

    override fun onDisable() {
        unlit = null
        drop()
    }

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
        val instance = if (surface != null && !interactive) {
            drop()
            null
        } else {
            val entity = owner.scene.extensionOrNull<Entity>() ?: client.player
            val panel = instance(script, surface, size, entity) ?: return
            if (main && owner.scene.extensionOrNull<Entity>()?.level() === client.level) {
                panel.seenFrame = TickHandler.renderFrame
                panel.reach = this.reach
                panel.interactive = this.interactive
                panel.doubleSided = this.doubleSided
                panel.origin = camera.position
                panel.worldPlacement = Matrix4f(placement)
            }
            panel
        }
        frame.viewToPreview?.let { placement.mulLocal(it) }
        val emissive = this.emissive
        val backdrop = this.backdrop
        val doubleSided = this.doubleSided
        val opaque = script?.background != null && weight == 1f
        val pass = if (opaque) RenderPasses.SURFACE else RenderPasses.TRANSLUCENT
        frame.submit(pass) { view ->
            val target = view.target ?: client.mainRenderTarget.takeIf { world }
            val projected = target?.takeIf { it.colorTextureId > 0 }?.let {
                UiPanelView(it.colorTextureId, it.depthTextureId, view.modelView, view.projection,
                    placement, size.width.toFloat(), size.height.toFloat(), doubleSided, backdrop)
            }
            val texture = if (instance != null) instance.render(TickHandler.renderFrame, System.nanoTime(), projected)
                else surface?.let { SceneUiImages.image(it, SceneImageRequest(size), projected) }
            if (texture != null) draw(view.buffers, placement, texture, light, doubleSided, weight, opaque, emissive)
        }
    }

    private fun draw(
        buffers: MultiBufferSource.BufferSource, matrix: Matrix4f, texture: ResourceLocation,
        light: Int, both: Boolean, alpha: Float, opaque: Boolean, emissive: Boolean,
    ) {
        val pose = PoseStack()
        pose.mulPose(matrix)
        val entry = pose.last()
        val renderType = when {
            emissive -> {
                val panel = unlit?.takeIf { it.texture == texture } ?: UnlitPanel(texture).also { unlit = it }
                if (opaque) panel.solid else panel.translucent
            }
            opaque -> RenderType.entitySolid(texture)
            else -> RenderType.entityTranslucentCull(texture)
        }
        val buffer = buffers.getBuffer(renderType)
        val mirrored = matrix.determinant3x3() < 0f
        fun face(sign: Float) {
            fun corner(x: Float, y: Float, u: Float, v: Float) {
                val vertex = buffer.addVertex(entry, sign * x, y, 0f).setUv(u, v)
                    .setColor(255, 255, 255, (255f * alpha).toInt())
                if (!emissive) vertex.setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(entry, 0f, 0f, sign)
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

/** Full block light still shades entity vertices by their normal. An emissive UI must preserve RGB. */
private class UnlitPanel(val texture: ResourceLocation) {
    val solid = type(false)
    val translucent = type(true)

    private fun type(blend: Boolean): RenderType {
        val state = RenderType.CompositeState.builder()
            .setDepthTestState(RenderStateShard.LEQUAL_DEPTH_TEST)
            .setTextureState(RenderStateShard.TextureStateShard(texture, false, false))
            .setShaderState(RenderStateShard.ShaderStateShard { ModShaders.UI_PANEL })
        if (blend) state.setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
            .setWriteMaskState(RenderStateShard.COLOR_WRITE)
        return RenderType.create(
            "hollowengine:ui_panel", DefaultVertexFormat.POSITION_TEX_COLOR, VertexFormat.Mode.QUADS,
            256, false, false, state.createCompositeState(false),
        )
    }
}

internal fun SceneObject.uiPanels(): List<ClientUiPanel> = componentsOfType<ClientUiPanel>().filter { it.isActive }
