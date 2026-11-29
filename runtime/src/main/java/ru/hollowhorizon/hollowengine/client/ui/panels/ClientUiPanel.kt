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
import ru.hollowhorizon.hollowengine.common.scene.ComponentLifecycle
import ru.hollowhorizon.hollowengine.common.scene.Renderable
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.ui.UiDefinitionRegistry
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanel
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.BoundsBuilder
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.UUID

/**
 * Client-side lifecycle and [Renderable] for a [UiPanel] component on a [SceneObject].
 */
internal class ClientUiPanel(
    val owner: SceneObject,
    val id: UUID,
    private var spec: UiPanel,
) : ComponentLifecycle, Renderable, Bounded {
    private var panel: UiPanelInstance? = null
    private var active = false

    override val hasDraws: Boolean get() = active && spec.panel.isNotBlank()

    override fun activate() {
        active = true
        SceneRenderables.register(owner, id, this)
    }

    override fun change(value: Any) {
        val next = value as? UiPanel ?: return
        spec = next
    }

    override fun suspend() {
        active = false
        SceneRenderables.unregister(owner, id)
        drop()
    }

    override fun remove() {
        active = false
        SceneRenderables.unregister(owner, id)
        drop()
    }

    override fun includeBounds(owner: SceneObject, builder: BoundsBuilder) {
        if (!active || !owner.visibleInHierarchy || spec.panel.isBlank()) return
        val halfW = spec.width * 0.5f
        val halfH = (panel?.definition?.let { spec.width * it.height / it.width } ?: spec.width) * 0.5f
        if (halfW <= 0f || halfH <= 0f) return
        builder.include(Bounds3f(Vec3f(-halfW, -halfH, -0.05f), Vec3f(halfW, halfH, 0.05f)), owner.worldTransform)
    }

    override fun collect(owner: SceneObject, id: UUID, frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        if (!active || !owner.isActive || !owner.visibleInHierarchy) return
        val hostEntity = owner.scene.context.capability(Entity::class)
        val shown = panel(hostEntity) ?: return
        val definition = shown.definition
        val width = spec.width
        val height = width * definition.height / definition.width
        val placement = Matrix4f(sceneToView)
            .mul(owner.worldTransform.asMatrix4f())
            .scale(width, height, 1f)

        shown.seenFrame = TickHandler.renderFrame
        shown.reach = spec.reach
        shown.interactive = spec.interactive
        if (!frame.isPreview && RenderManager.isWorldPass && !RenderManager.isShadowPass && hostEntity != null) {
            val camera = Minecraft.getInstance().gameRenderer.mainCamera.position
            shown.worldPlacement = Matrix4f()
                .translation(camera.x.toFloat(), camera.y.toFloat(), camera.z.toFloat())
                .mul(placement)
        }

        val drawPlacement = Matrix4f(placement)
        frame.viewToPreview?.let { drawPlacement.mulLocal(it) }
        val brightness = if (spec.emissive) LightTexture.FULL_BRIGHT else light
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

    private fun panel(hostEntity: Entity?): UiPanelInstance? {
        val id = ResourceLocation.tryParse(spec.panel) ?: return drop()
        val definition = UiDefinitionRegistry.panel(id) ?: return drop()
        val entity = hostEntity ?: Minecraft.getInstance().player ?: return drop()
        val current = panel
        if (current != null && current.definition === definition && current.entity === entity) return current
        drop()
        return UiPanelInstance(definition, entity).also {
            panel = it
            UiPanels.add(it)
        }
    }

    private fun drop(): UiPanelInstance? {
        panel?.let {
            UiPanels.remove(it)
            it.close()
        }
        panel = null
        return null
    }
}

internal fun SceneObject.uiPanels(): List<ClientUiPanel> =
    components.keys.mapNotNull { id -> if (componentEnabled(id)) componentLifecycle(id) as? ClientUiPanel else null }
