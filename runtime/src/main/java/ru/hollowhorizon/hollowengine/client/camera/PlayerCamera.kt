package ru.hollowhorizon.hollowengine.client.camera

import net.minecraft.client.Camera
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.GameRenderer
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.bootstrap.runtime.RuntimeBridge
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.render.CameraSetupEvent
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

/** One evaluation per player frame. Vanilla still applies its own camera collision and dynamic FOV. */
internal object PlayerCamera {
    private var frame = Long.MIN_VALUE
    private var directed = false
    private lateinit var original: CameraTransform
    private lateinit var result: CameraTransform

    fun setup(
        renderer: GameRenderer, camera: Camera, yaw: Float, pitch: Float, roll: Float, partialTick: Float,
        positioned: Boolean,
    ): RuntimeBridge.CameraSetup {
        if (camera !== renderer.mainCamera) return RuntimeBridge.CameraSetup(yaw, pitch, roll)
        if (frame != TickHandler.renderFrame) {
            val client = Minecraft.getInstance()
            val pose = CameraDirector.currentPose
            val event = CameraSetupEvent(renderer, camera, partialTick, pose?.yaw ?: yaw, pose?.pitch ?: pitch, pose?.roll ?: roll)
            CameraSetupEvent.post(event)
            // NeoForge emits ComputeCameraAngles before moving the eye and applying the third-person offset.
            val eye = pose?.position?.let { Vec3(it.x.toDouble(), it.y.toDouble(), it.z.toDouble()) }
                ?: if (positioned) camera.position else camera.entity.getEyePosition(partialTick)
            val target = client.mainRenderTarget
            val view = WorldViews.primary
            original = CameraTransform(eye, Vec3f(event.pitch, event.yaw, event.roll), pose?.fov ?: client.options.fov().get().toFloat())
            val context = CameraContext(view.id, original, client.level, client.player, TickHandler.gameTime / 20f,
                partialTick, target.width.toFloat() / target.height.coerceAtLeast(1))
            result = view.effects.prepare(view.context, context)
            directed = pose != null
            frame = TickHandler.renderFrame
        }
        return RuntimeBridge.CameraSetup(result.rotation.y, result.rotation.x, result.rotation.z)
    }

    fun override(camera: Camera): RuntimeBridge.CameraOverride {
        if (!prepared(camera) || !directed && result.eye == original.eye) return RuntimeBridge.CameraOverride.NONE
        val eye = if (directed) result.eye else camera.position.add(result.eye.subtract(original.eye))
        return RuntimeBridge.CameraOverride(true, eye.x, eye.y, eye.z, result.rotation.y,
            result.rotation.x, result.rotation.z, result.fov.toDouble())
    }

    fun fov(camera: Camera, vanilla: Double, changing: Boolean): Double {
        if (!prepared(camera)) return vanilla
        if (directed) return result.fov.toDouble()
        if (!changing || original.fov == result.fov) return vanilla
        return (vanilla + (result.fov - original.fov)).coerceIn(1.0, 179.0)
    }

    private fun prepared(camera: Camera) =
        frame == TickHandler.renderFrame && camera === Minecraft.getInstance().gameRenderer.mainCamera
}
