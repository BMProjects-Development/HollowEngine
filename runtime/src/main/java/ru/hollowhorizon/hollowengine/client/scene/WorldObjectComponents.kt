package ru.hollowhorizon.hollowengine.client.scene

import net.minecraft.client.Minecraft
import org.joml.Matrix4d
import org.joml.Quaternionf
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.fillAnimationVariables
import ru.hollowhorizon.hollowengine.client.render.RenderManager
import ru.hollowhorizon.hollowengine.client.sounds.sounds
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.WorldCameraPreviewRenderer
import ru.hollowhorizon.hollowengine.client.vfx.vfx
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.colliders.hostPosition
import ru.hollowhorizon.hollowengine.common.colliders.hostRotation
import ru.hollowhorizon.hollowengine.common.colliders.hostScale
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderLevelStageEvent

internal object WorldObjectComponents {
    private val sceneToWorld = Matrix4d()
    private val rotation = Quaternionf()
    private val animation = AnimatorEvaluationContext()

    fun update(event: RenderLevelStageEvent) {
        val level = Minecraft.getInstance().level ?: return
        val updateAudio = !RenderManager.isShadowPass && !WorldCameraPreviewRenderer.isRendering
        AttachmentRegistry.forEachSceneRoot(level) { entity, root ->
            val context = root.scene.context as? ClientSceneContext ?: return@forEachSceneRoot
            if (context.hostEntity == null) context.hostEntity = entity
            val sounds = if (updateAudio) context.sounds else null
            val vfx = context.vfx
            if (vfx?.hasDraws != true && sounds?.hasActive != true) return@forEachSceneRoot
            val position = hostPosition(entity, event.partialTick)
            val hostRot = hostRotation(entity, event.partialTick)
            val scale = hostScale(entity, event.partialTick)
            sceneToWorld.translation(position.x, position.y, position.z)
                .rotate(rotation.set(hostRot.x, hostRot.y, hostRot.z, hostRot.w))
                .scale(scale.x.toDouble(), scale.y.toDouble(), scale.z.toDouble())
            val variables = if (vfx?.needsAnimationVariables == true) {
                animation.also { fillAnimationVariables(it, entity, event.partialTick) }
            } else null
            sounds?.updateSpatial(sceneToWorld, entity, (root.createdId ?: entity.uuid).toString(), TickHandler.renderFrame)
            vfx?.updateWorld(sceneToWorld, event.camera.position, variables)
        }
    }
}
