package ru.hollowhorizon.hollowengine.client.ui.panels

import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.LightTexture
import net.minecraft.client.renderer.RenderType
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.RenderContext
import ru.hollowhorizon.hollowengine.client.render.RenderManager
import ru.hollowhorizon.hollowengine.client.utils.math.asMatrix4f
import ru.hollowhorizon.hollowengine.common.scene.ComponentLifecycle
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.ui.UiDefinitionRegistry
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanelAttachmentSpec

/**
 * Client-side lifecycle and quad renderer for a [UiPanelAttachmentSpec] component on a [SceneObject].
 */
internal class ClientUiPanel(
    val owner: SceneObject,
    private var spec: UiPanelAttachmentSpec,
) : ComponentLifecycle {
    private var panel: UiPanelInstance? = null
    private var active = false

    override fun activate() {
        active = true
    }

    override fun change(value: Any) {
        val next = value as? UiPanelAttachmentSpec ?: return
        spec = next
    }

    override fun suspend() {
        active = false
        drop()
    }

    override fun remove() {
        active = false
        drop()
    }

    fun render(context: RenderContext, carrier: () -> Entity?) {
        if (!active || !owner.modelVisible) return
        val shown = panel(carrier) ?: return
        val definition = shown.definition
        val width = spec.width
        val height = width * definition.height / definition.width
        val placement = Matrix4f(context.stack.last().pose())
            .mul(owner.worldTransform.asMatrix4f())
            .scale(width, height, 1f)

        shown.seenFrame = TickHandler.renderFrame
        shown.reach = spec.reach
        shown.interactive = spec.interactive
        if (RenderManager.isWorldPass && !RenderManager.isShadowPass && carrier() != null) {
            val camera = Minecraft.getInstance().gameRenderer.mainCamera.position
            shown.worldPlacement = Matrix4f().translation(camera.x.toFloat(), camera.y.toFloat(), camera.z.toFloat())
                .mul(placement)
        }

        val brightness = if (spec.emissive) LightTexture.FULL_BRIGHT else context.light
        val pose = context.stack.last().copy()
        pose.pose().set(placement)
        val buffer = context.source.getBuffer(RenderType.entitySolid(shown.texture))
        fun corner(x: Float, y: Float, u: Float, v: Float) {
            buffer.addVertex(pose, x, y, 0f).setColor(-1).setUv(u, v).setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(brightness).setNormal(pose, 0f, 0f, 1f)
        }
        corner(-0.5f, -0.5f, 0f, 0f)
        corner(0.5f, -0.5f, 1f, 0f)
        corner(0.5f, 0.5f, 1f, 1f)
        corner(-0.5f, 0.5f, 0f, 1f)
    }

    private fun panel(carrier: () -> Entity?): UiPanelInstance? {
        val id = ResourceLocation.tryParse(spec.panel) ?: return drop()
        val definition = UiDefinitionRegistry.panel(id) ?: return drop()
        val entity = carrier() ?: Minecraft.getInstance().player ?: return drop()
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
