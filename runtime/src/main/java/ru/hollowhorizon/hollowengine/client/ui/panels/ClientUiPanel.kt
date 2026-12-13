package ru.hollowhorizon.hollowengine.client.ui.panels

import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.LightTexture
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
import ru.hollowhorizon.hollowengine.client.render.SceneRenderables
import ru.hollowhorizon.hollowengine.client.utils.math.asMatrix4f
import ru.hollowhorizon.hollowengine.common.scene.Bounded
import ru.hollowhorizon.hollowengine.common.scene.Renderable
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.componentsOfType
import ru.hollowhorizon.hollowengine.common.ui.UiDefinitionRegistry
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanel
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.BoundsBuilder
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.UUID

/** Client-side [Renderable] and [Bounded] implementation of [UiPanel]. */
internal class ClientUiPanel : UiPanel(), Renderable, Bounded {
    private var instance: UiPanelInstance? = null

    override val hasDraws: Boolean get() = isActive && panel.isNotBlank()

    override fun onEnable() {
        SceneRenderables.register(owner as SceneObject, componentId, this)
    }

    override fun onDisable() {
        SceneRenderables.unregister(owner as SceneObject, componentId)
        drop()
    }

    override fun includeBounds(owner: SceneObject, builder: BoundsBuilder) {
        if (!isActive || !owner.isVisible || panel.isBlank()) return
        val halfW = width * 0.5f
        val halfH = (instance?.definition?.let { width * it.height / it.width } ?: width) * 0.5f
        if (halfW <= 0f || halfH <= 0f) return
        builder.include(Bounds3f(Vec3f(-halfW, -halfH, -0.05f), Vec3f(halfW, halfH, 0.05f)), owner.worldTransform)
    }

    override fun collect(owner: SceneObject, id: UUID, frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        if (!isActive || !owner.isActive || !owner.isVisible) return
        val hostEntity = owner.scene.extensionOrNull(Entity::class)
        val shown = resolveInstance(hostEntity) ?: return
        val definition = shown.definition
        val height = width * definition.height / definition.width
        val placement = Matrix4f(sceneToView)
            .mul(owner.worldTransform.asMatrix4f())
            .scale(width, height, 1f)

        shown.seenFrame = TickHandler.renderFrame
        shown.reach = reach
        shown.interactive = interactive
        if (!frame.isPreview && RenderManager.isWorldPass && !RenderManager.isShadowPass && hostEntity != null) {
            val camera = Minecraft.getInstance().gameRenderer.mainCamera.position
            shown.worldPlacement = Matrix4f()
                .translation(camera.x.toFloat(), camera.y.toFloat(), camera.z.toFloat())
                .mul(placement)
        }

        val drawPlacement = Matrix4f(placement)
        frame.viewToPreview?.let { drawPlacement.mulLocal(it) }
        val brightness = if (emissive) LightTexture.FULL_BRIGHT else light
        val texture = shown.texture
        frame.submit(RenderPasses.SURFACE) {
            val pose = PoseStack()
            pose.mulPose(drawPlacement)
            val entry = pose.last()
            val renderType = RenderType.entitySolid(texture)
            val buffers = Minecraft.getInstance().renderBuffers().bufferSource()
            val buffer = buffers.getBuffer(renderType)
            fun corner(x: Float, y: Float, u: Float, v: Float) {
                buffer.addVertex(entry, x, y, 0f).setColor(-1).setUv(u, v).setOverlay(OverlayTexture.NO_OVERLAY)
                    .setLight(brightness).setNormal(entry, 0f, 0f, 1f)
            }
            corner(-0.5f, -0.5f, 0f, 0f)
            corner(0.5f, -0.5f, 1f, 0f)
            corner(0.5f, 0.5f, 1f, 1f)
            corner(-0.5f, 0.5f, 0f, 1f)
            buffers.endBatch(renderType)
        }
    }

    private fun resolveInstance(hostEntity: Entity?): UiPanelInstance? {
        val id = ResourceLocation.tryParse(panel) ?: return drop()
        val definition = UiDefinitionRegistry.panel(id) ?: return drop()
        val entity = hostEntity ?: Minecraft.getInstance().player ?: return drop()
        val current = instance
        if (current != null && current.definition === definition && current.entity === entity) return current
        drop()
        return UiPanelInstance(definition, entity).also {
            instance = it
            UiPanels.add(it)
        }
    }

    private fun drop(): UiPanelInstance? {
        instance?.let {
            UiPanels.remove(it)
            it.close()
        }
        instance = null
        return null
    }
}

internal fun SceneObject.uiPanels(): List<ClientUiPanel> =
    componentsOfType<ClientUiPanel>().filter { it.isActive }
