package ru.hollowhorizon.hollowengine.client.sounds

import net.minecraft.client.Minecraft
import net.minecraft.client.resources.sounds.SoundInstance
import net.minecraft.client.sounds.ChannelAccess
import net.minecraft.sounds.SoundSource
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Quaterniond
import org.joml.Vector3d
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.forEachAudioListener
import ru.hollowhorizon.hollowengine.common.scene.worldPosition
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import kotlin.math.exp

internal class ListeningPoint(
    val position: Vec3, val view: Quaterniond, val volume: Float, val velocity: Vec3 = Vec3.ZERO,
)

/** One playing source, with distance measured separately in each camera's space. */
internal class SpatialMix {
    private val direction = Vector3d()
    private var pitchSum = 0f
    var gain = 0f
        private set
    val pitch get() = if (gain > 0f) pitchSum / gain else 1f
    val position get() = if (gain > 0f) Vec3(direction.x / gain, direction.y / gain, direction.z / gain) else Vec3.ZERO

    fun add(listener: ListeningPoint, source: Vec3, falloff: Float, pitch: Float = 1f) {
        val contribution = listener.volume * falloff
        if (contribution <= 0f || !contribution.isFinite()) return
        val point = source.subtract(listener.position)
        val local = listener.view.transform(Vector3d(point.x, point.y, point.z))
        if (local.lengthSquared() > 0.0) local.normalize()
        direction.fma(contribution.toDouble(), local)
        pitchSum += pitch * contribution
        gain += contribution
    }

    fun addLinear(listener: ListeningPoint, source: Vec3, range: Float) {
        if (range > 0f) add(listener, source, (1.0 - listener.position.distanceTo(source) / range).toFloat())
    }
}

/** Client thread. OpenAL receives a single relative source, never a second copy of the stream. */
internal object CameraAudio {
    private var points = mutableMapOf<SceneObject, ListeningPoint>()
    val listeners get() = points.values
    private var restore = false

    fun reset() {
        points.clear()
        restore = false
    }

    private fun listener(node: SceneObject, gain: Float): ListeningPoint? {
        val eye = node.worldPosition()
        val turn = node.scene.context.worldSpace().rotation * node.worldTransform.getRotation()
        if (!eye.isFinite || !turn.sqrLength().isFinite() || turn.sqrLength() <= 0f) return null
        val view = Quaterniond(turn.x.toDouble(), turn.y.toDouble(), turn.z.toDouble(), turn.w.toDouble())
            .normalize().conjugate()
        return ListeningPoint(Vec3(eye.x, eye.y, eye.z), view, gain)
    }

    /** Preview listeners belong to one document and never redirect the game's other sounds. */
    fun preview(scene: Scene, viewport: (() -> Matrix4f)?) = buildList {
        scene.forEachAudioListener { node, volume -> listener(node, volume)?.let(::add) }
        if (isEmpty() && viewport != null) {
            val view = viewport()
            val eye = view.originAffine(Vector3f())
            val space = scene.context.worldSpace()
            val point = space.toWorld(Vec3f(eye.x, eye.y, eye.z))
            val turn = space.rotation
            val rotation = Quaterniond(turn.x.toDouble(), turn.y.toDouble(), turn.z.toDouble(), turn.w.toDouble())
            val orientation = view.getNormalizedRotation(Quaterniond()).mul(rotation.normalize().conjugate())
            add(ListeningPoint(Vec3(point.x, point.y, point.z), orientation, 1f))
        }
    }

    fun update(seconds: Float) {
        val next = mutableMapOf<SceneObject, ListeningPoint>()
        for (connection in WorldViews.primary.context.snapshot()) {
            if (connection.replaces != null) continue
            connection.binding.scene.forEachAudioListener { node, volume ->
                val point = listener(node, volume) ?: return@forEachAudioListener
                val position = point.position
                val old = points[node]
                val velocity = if (old == null || seconds <= 0f) Vec3.ZERO else {
                    val keep = exp(-seconds / 0.15).toDouble()
                    old.velocity.scale(keep).add(position.subtract(old.position).scale((1.0 - keep) / seconds))
                }
                next[node] = ListeningPoint(position, point.view, volume, velocity)
            }
        }
        restore = points.isNotEmpty() && next.isEmpty()
        points = next
    }

    fun apply(instance: SoundInstance, handle: ChannelAccess.ChannelHandle) {
        if (points.isEmpty() && !restore) return
        if (instance.isRelative || instance.attenuation != SoundInstance.Attenuation.LINEAR) return
        val source = Vec3(instance.x, instance.y, instance.z)
        val range = instance.volume.coerceAtLeast(1f) * instance.sound.attenuationDistance
        val category = if (instance.source == SoundSource.MASTER) 1f else
            Minecraft.getInstance().options.getSoundSourceVolume(instance.source)
        val volume = (instance.volume * category).coerceIn(0f, 1f)
        if (restore) {
            handle.execute {
                it.setRelative(false)
                it.linearAttenuation(range)
                it.setSelfPosition(source)
                it.setVolume(volume)
            }
            return
        }
        val mix = SpatialMix()
        for (listener in listeners) mix.addLinear(listener, source, range)
        val position = mix.position
        val gain = (volume * mix.gain).coerceIn(0f, 1f)
        handle.execute {
            it.setRelative(true)
            it.disableAttenuation()
            it.setSelfPosition(position)
            it.setVolume(gain)
        }
    }
}
