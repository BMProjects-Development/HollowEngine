package ru.hollowhorizon.hollowengine.client.ui.scene

import net.minecraft.resources.ResourceLocation
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.fillAnimationVariables
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.ensureModelsReady
import ru.hollowhorizon.hollowengine.client.vfx.SceneVfxEffects
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.evaluatePoses
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSceneView

/** The widget owns playback. Its presentations can draw it at different resolutions in the same frame. */
internal class ClientUiSceneView : UiSceneView() {
    private var root: SceneObject? = null
    private var preparedFrame = Long.MIN_VALUE

    override fun onChanged(paths: Set<SchemaPath>) {
        if (paths.any { it.rootField?.name == "source" }) release()
    }

    override fun onDisable() = release()

    private fun release() {
        val previous = root
        root = null
        preparedFrame = Long.MIN_VALUE
        previous?.scene?.close()
    }

    /** A nested panel may indirectly display a prefab that already contains it. */
    private class Sources(val ids: Set<ResourceLocation>)

    private fun mount(source: SceneSource): SceneObject? {
        val id = ScenePrefabs.parse(source.location) ?: return null
        val ancestors = scene.extensionOrNull<Sources>()?.ids.orEmpty()
        if (id in ancestors) return null
        val content = Scene(ClientSceneContext())
        try {
            content.setExtension(Sources(ancestors + id))
            content.extension { SceneVfxEffects(offscreen = true) }.asset = id.toString()
            return content.create("content").also { it.setSceneSource(source) }
        } catch (failure: Throwable) {
            content.close()
            throw failure
        }
    }

    internal fun prepare(
        view: UiSceneView,
        frame: Long = TickHandler.renderFrame,
        ticks: Long = TickHandler.currentFrame.toLong(),
        partialTick: Float = TickHandler.partialTick,
    ): SceneObject? {
        if (!isActive) return null
        val asset = source ?: return null
        val target = root ?: mount(asset)?.also { root = it } ?: return null
        if (preparedFrame == frame) return target
        target.ensureModelsReady()
        target.scene.evaluatePoses(frame = frame) {
            AnimatorEvaluationContext().also {
                fillAnimationVariables(it, null, partialTick, ticks)
            }
        }
        val eye = view.cameraPosition
        target.scene.vfxEffects?.updateOffscreen(
            Vec3(eye.x.toDouble(), eye.y.toDouble(), eye.z.toDouble()), ticks + partialTick, partialTick,
        )
        preparedFrame = frame
        return target
    }
}
