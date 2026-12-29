package ru.hollowhorizon.hollowengine.client.editor

import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.decals.DecalDraw
import ru.hollowhorizon.hollowengine.client.decals.decals
import ru.hollowhorizon.hollowengine.client.render.RenderManager
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.render.relativeTo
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
        if (!RenderManager.isWorldPass || RenderManager.isShadowPass) return
        val (decal, space) = WorldObjectParts.selectedDecal(event.partialTick) ?: return
        val owner = decal.sceneObject ?: return
        val camera = event.camera.position
        val placement = space.relativeTo(Matrix4f(), camera.x, camera.y, camera.z).mul(owner.worldTransform.asMatrix4f())
        WorldViews.current.frame.decals().add(DecalDraw(owner, decal, placement, overlay = true))
    }
}
