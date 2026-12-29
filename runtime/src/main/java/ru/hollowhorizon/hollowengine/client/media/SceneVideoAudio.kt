package ru.hollowhorizon.hollowengine.client.media

import net.minecraft.client.Minecraft
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import ru.hollowhorizon.hollowengine.api.VideoAudioPlacement
import ru.hollowhorizon.hollowengine.client.sounds.CameraAudio
import ru.hollowhorizon.hollowengine.client.sounds.ListeningPoint
import ru.hollowhorizon.hollowengine.client.sounds.SpatialMix
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.worldPosition

private val silent = VideoAudioPlacement(Vec3.ZERO, 0f)

/** The same listener-relative mix as scene sounds, applied once per player, independent of texture consumers. */
internal fun videoAudioPlacement(node: SceneObject?, range: Float): VideoAudioPlacement {
    if (node == null || !node.isVisible || !range.isFinite() || range <= 0f) return silent
    val position = node.worldPosition()
    if (!position.isFinite) return silent
    val source = Vec3(position.x, position.y, position.z)
    val mix = SpatialMix()
    val listeners = CameraAudio.listeners
    if (listeners.isEmpty()) {
        val camera = Minecraft.getInstance().gameRenderer.mainCamera
        val listener = ListeningPoint(camera.position, Quaterniond(camera.rotation()).conjugate(), 1f)
        mix.addLinear(listener, source, range)
    } else {
        for (listener in listeners) mix.addLinear(listener, source, range)
    }
    return VideoAudioPlacement(mix.position, mix.gain.coerceAtMost(1f))
}
