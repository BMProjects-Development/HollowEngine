package ru.hollowhorizon.hollowengine.client.ui.panels

import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.ui.scene.routeSceneUiEvent
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.UiDefinitionRegistry
import ru.hollowhorizon.hollowengine.common.ui.UiPanelDefinition
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanel
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.BoundsBuilder
import java.util.UUID

/** The original script format keeps its own scope and packet route. */
internal class ClientUiPanel : UiPanel(), Renderable, Bounded {
    private val plane = WorldPanel<UiPanelDefinition>(this, opaque = true)
    private fun definition() = ResourceLocation.tryParse(panel)?.let(UiDefinitionRegistry::panel)
    override val hasDraws get() = isActive && panel.isNotBlank()
    override fun onDisable() = plane.close()
    override fun includeBounds(owner: SceneObject, builder: BoundsBuilder) {
        if (!hasDraws) return
        val def = definition() ?: return
        plane.bounds(owner, builder, SurfaceResolution(def.width, def.height))
    }

    override fun collect(owner: SceneObject, id: UUID, frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        val def = definition() ?: return plane.close()
        val entity = owner.scene.extensionOrNull<Entity>() ?: Minecraft.getInstance().player ?: return plane.close()
        val size = SurfaceResolution(def.width, def.height)
        plane.collect(owner, frame, sceneToView, light, size) {
            plane.instance(def, entity, size) { UiPanelInstance(def, entity) }
        }
    }
}

internal fun SceneObject.uiPanels(): List<ClientUiPanel> =
    componentsOfType<ClientUiPanel>().filter { it.isActive }

internal class ClientWorldProjection : WorldProjection(), Renderable, Bounded {
    private val plane = WorldPanel<UiSurface>(this, opaque = false)
    override val hasDraws get() = isActive && resolveSurface()?.resolution?.valid() == true
    override fun onDisable() = plane.close()
    override fun includeBounds(owner: SceneObject, builder: BoundsBuilder) {
        if (!isActive) return
        plane.bounds(owner, builder, resolveSurface()?.resolution ?: return)
    }

    override fun collect(owner: SceneObject, id: UUID, frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        val surface = resolveSurface() ?: return plane.close()
        val size = surface.resolution ?: return plane.close()
        if (!interactive) plane.close()
        plane.collect(owner, frame, sceneToView, light, size, passive = if (interactive) null else surface) {
            plane.instance(surface, owner.scene.extensionOrNull<Entity>(), size) {
                UiPanelInstance(surface, size, 1, id.toString(), true) { event -> routeSceneUiEvent(this, event) }
            }
        }
    }
}
