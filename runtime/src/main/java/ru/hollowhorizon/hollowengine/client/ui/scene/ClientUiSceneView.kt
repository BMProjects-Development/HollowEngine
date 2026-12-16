package ru.hollowhorizon.hollowengine.client.ui.scene

import kotlin.reflect.KClass
import org.joml.Quaternionf
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.common.utils.math.*
import kotlin.math.*
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.common.events.factory.EventSubscription
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.fillAnimationVariables
import ru.hollowhorizon.hollowengine.client.render.SceneRenderables
import ru.hollowhorizon.hollowengine.client.scene.ensureModelsReady
import ru.hollowhorizon.hollowengine.client.vfx.SceneVfxEffects
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.evaluatePoses
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSceneView

/** The widget owns playback. Its presentations can draw it at different resolutions in the same frame. */
internal class ClientUiSceneView : UiSceneView() {
    private val draws = SceneRenderables()
    private val effects = SceneVfxEffects(offscreen = true)
    private var preparedFrame = Long.MIN_VALUE
    private var subscription: EventSubscription? = null
    private var bounds: Bounds3f? = null
    private var rendering = false

    override fun <T : Any> extensionOrNull(type: KClass<T>): T? = when (type) {
        SceneRenderables::class -> type.java.cast(draws)
        SceneVfxEffects::class -> type.java.cast(effects)
        else -> super.extensionOrNull(type)
    }

    override fun onEnable() {
        subscription = scene.onChanged.register { event ->
            val owner = event.owner as? SceneObject
            if (owner === sceneObject || owner?.spatialScope === this) bounds = null
        }
    }

    override fun onDisable() {
        subscription?.close()
        subscription = null
        bounds = null
        preparedFrame = Long.MIN_VALUE
    }

    override fun onDestroy() = effects.close()

    internal fun contentBounds(): Bounds3f? =
        bounds ?: sceneObject?.calculateBounds(this)?.also { bounds = it }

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
        aspect: Float = 1f,
    ): SceneObject? {
        if (!isActive) return null
        val target = sceneObject ?: return null
        if (target.children.isEmpty()) return null
        if (preparedFrame == frame) return target
        target.ensureModelsReady()
        target.scene.evaluatePoses(frame = frame, scopeRoot = target) {
            AnimatorEvaluationContext().also {
                fillAnimationVariables(it, null, partialTick, ticks)
            }
        }
        val eye = view.cameraEye(target, aspect)
        effects.updateOffscreen(
            Vec3(eye.x.toDouble(), eye.y.toDouble(), eye.z.toDouble()), ticks + partialTick, partialTick,
        )
        preparedFrame = frame
        return target
    }
}

internal fun UiSceneView.cameraEye(root: SceneObject?, aspect: Float): Vec3f {
    if (!autoFrame || root == null) return cameraPosition
    val bounds = (root.childScope as? ClientUiSceneView)?.contentBounds() ?: return cameraPosition
    val rotation = eulerRotationXyz(cameraRotation)
    val halfAngle = fov.coerceIn(1f, 179f) * PI.toFloat() / 360f
    val limitingAngle = atan(tan(halfAngle) * aspect.coerceIn(0.01f, 1f))
    val distance = bounds.size.length().coerceAtLeast(0.1f) * 0.5f / sin(limitingAngle)
    val offset = Quaternionf(rotation.x, rotation.y, rotation.z, rotation.w)
        .transform(cameraPosition.x, cameraPosition.y, cameraPosition.z + distance, Vector3f())
    return bounds.center + Vec3f(offset.x, offset.y, offset.z)
}
