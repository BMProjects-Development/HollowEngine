package ru.hollowhorizon.hollowengine.client.editor

import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.decals.DecalDraw
import ru.hollowhorizon.hollowengine.client.decals.decals
import ru.hollowhorizon.hollowengine.client.render.RenderManager
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.ui.ide.WorldObjectParts
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.WorldCameraPreviewRenderer
import ru.hollowhorizon.hollowengine.client.utils.math.asMatrix4f
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderLevelStageEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderStage

/**
 * Highlights the currently selected decal in the world render pass so its projected surfaces are
 * clearly visible while editing; wireframe guides and handles are provided by [DecalGizmoProvider].
 */
@ClientOnly
internal object DecalPartOverlay {
    /** Hands the decal over as where it lands, before the decals of the frame are drawn. */
    @SubscribeEvent
    fun onRenderLevel(event: RenderLevelStageEvent) {
        if (WorldCameraPreviewRenderer.isRendering || event.stage != RenderStage.AFTER_ENTITIES) return
        val (decal, matrix) = WorldObjectParts.selectedDecal(event.partialTick) ?: return
        val camera = event.camera.position
        val world = matrix.asMatrix4f()
        val placement = Matrix4f(world).setTranslation(
            (world.m30() - camera.x).toFloat(),
            (world.m31() - camera.y).toFloat(),
            (world.m32() - camera.z).toFloat(),
        )

        if (RenderManager.isWorldPass && !RenderManager.isShadowPass) {
            val owner = decal.sceneObject ?: return
            WorldViews.current.frame.decals().add(DecalDraw(owner, decal, placement, overlay = true))
        }
    }
}
