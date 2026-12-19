package ru.hollowhorizon.hollowengine.client.ui.scene

import kotlin.reflect.KClass
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.fillAnimationVariables
import ru.hollowhorizon.hollowengine.client.render.SceneRenderables
import ru.hollowhorizon.hollowengine.client.scene.ensureModelsReady
import ru.hollowhorizon.hollowengine.client.vfx.SceneVfxEffects
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.pose.evaluatePoses
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSceneView
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

/** The widget owns playback. Its presentations can draw it at different resolutions in the same frame. */
internal class ClientUiSceneView : UiSceneView() {
    private val draws = SceneRenderables()
    private val effects = SceneVfxEffects(offscreen = true)
    private var preparedFrame = Long.MIN_VALUE
    private var rendering = false

    override fun <T : Any> extensionOrNull(type: KClass<T>): T? = when (type) {
        SceneRenderables::class -> type.java.cast(draws)
        SceneVfxEffects::class -> type.java.cast(effects)
        else -> super.extensionOrNull(type)
    }

    override fun onDisable() {
        preparedFrame = Long.MIN_VALUE
    }

    override fun onDestroy() = effects.close()

    /** A nested panel may indirectly sample the surface that contains this view. */
    internal fun render(draw: () -> Unit) {
        if (rendering || !isActive) return
        rendering = true
        try {
            draw()
        } finally {
            rendering = false
        }
    }

    internal fun prepare(
        view: UiSceneView,
        frame: Long = TickHandler.renderFrame,
        ticks: Long = TickHandler.currentFrame.toLong(),
        partialTick: Float = TickHandler.partialTick,
        eye: Vec3f = view.cameraPosition,
    ): SceneObject? {
        if (!isActive) return null
        val target = sceneObject ?: return null
        if (target.children.isEmpty()) return null
        if (preparedFrame == frame) return target
        target.ensureModelsReady()
        if (effects.timelineDriven) {
            effects.setCamera(Vec3(eye.x.toDouble(), eye.y.toDouble(), eye.z.toDouble()))
            preparedFrame = frame
            return target
        }
        target.scene.evaluatePoses(frame = frame, scopeRoot = target) {
            AnimatorEvaluationContext().also {
                fillAnimationVariables(it, null, partialTick, ticks)
            }
        }
        effects.updateOffscreen(
            Vec3(eye.x.toDouble(), eye.y.toDouble(), eye.z.toDouble()), ticks + partialTick, partialTick,
        )
        preparedFrame = frame
        return target
    }
}
