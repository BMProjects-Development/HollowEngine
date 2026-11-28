package ru.hollowhorizon.hollowengine.client.vfx

import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.sounds.SoundEmitter
import ru.hollowhorizon.hollowengine.client.sounds.SoundEmitterState
import ru.hollowhorizon.hollowengine.client.sounds.SyncedSound
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.sounds.SoundMode
import ru.hollowhorizon.hollowengine.common.sounds.SoundSource
import ru.hollowhorizon.hollowengine.common.vfx.VfxProperty
import ru.hollowhorizon.hollowengine.common.vfx.VfxSoundSpec
import java.util.UUID

/**
 * Plays the sound of a [VfxSoundSpec] node from where the node is, timed from when it turned on. In the world it
 * comes from the effect; in a preview, which has no place in the world, from all around the listener.
 */
class VfxSoundNode(
    owner: SceneObject,
    componentId: UUID,
    spec: VfxSoundSpec,
) : VfxBehaviorComponent<VfxSoundSpec>(owner, componentId, spec) {
    private var volume: VfxFloatSampler = VfxSamplers.driven(VfxSamplers.scalar(spec.volume, expressions, 1f, VfxRangeMode.PER_PARTICLE), drive(VfxProperty.SOUND_VOLUME))
    private var pitch: VfxFloatSampler = VfxSamplers.driven(VfxSamplers.scalar(spec.pitch, expressions, 1f, VfxRangeMode.PER_PARTICLE), drive(VfxProperty.SOUND_PITCH))
    private var source: SoundSource? = null
    private var inWorld: Boolean = false
    private var sound: SyncedSound? = null

    /** The effect's time when the node turned on, NaN while it is off. */
    private var since = Float.NaN
    private var lastFrame = Long.MIN_VALUE

    /** Last playback update. The sound falls silent once its effect stops updating. */
    private var lastSeen = 0L

    override fun onBind() {
        val currentEffect = effect ?: return
        volume = VfxSamplers.driven(
            VfxSamplers.scalar(spec.volume, expressions, 1f, VfxRangeMode.PER_PARTICLE),
            drive(VfxProperty.SOUND_VOLUME),
        )
        pitch = VfxSamplers.driven(
            VfxSamplers.scalar(spec.pitch, expressions, 1f, VfxRangeMode.PER_PARTICLE),
            drive(VfxProperty.SOUND_PITCH),
        )
        source = spec.source.takeIf(String::isNotBlank)?.let { text ->
            runCatching { SoundSource.parse(text) }
                .onFailure { HollowEngine.LOGGER.error("Invalid sound '{}' in effect {}", text, currentEffect.asset, it) }
                .getOrNull()
        }
        val nextInWorld = currentEffect.environment is VfxWorldEnvironment
        if (sound == null || inWorld != nextInWorld) {
            sound?.close()
            inWorld = nextInWorld
            sound = if (inWorld) SyncedSound() else SyncedSound("hollowengine:vfx-preview/${currentEffect.asset}/$key")
        }
    }

    override fun update(dt: Float) {
        val currentEffect = effect ?: return
        val active = isNodeActive
        if (active && since.isNaN()) since = currentEffect.time
        if (!active) since = Float.NaN
    }

    override fun restart() {
        since = Float.NaN
    }

    override fun stop(immediate: Boolean) {
        sound?.stop(if (immediate) 0f else null)
    }

    override fun pause() {
        sound?.pause()
    }

    override fun close() {
        sound?.close()
        sound = null
    }

    override fun frame() {
        val frame = TickHandler.renderFrame
        if (frame == lastFrame) return
        lastFrame = frame
        lastSeen = System.nanoTime()

        val source = source ?: return
        val currentEffect = effect ?: return
        val activeSound = sound ?: return
        if (since.isNaN() || currentEffect.isPaused || currentEffect.isStopping) {
            if (activeSound.isPlaying) activeSound.stop()
            return
        }
        val playback = spec.playback.let {
            it.copy(
                volume = it.volume * volume.eval(context).coerceAtLeast(0f),
                pitch = it.pitch * pitch.eval(context).coerceAtLeast(MIN_PITCH),
                mode = if (inWorld) it.mode else SoundMode.GLOBAL,
            )
        }
        activeSound.update(source, playback, emitter(), (currentEffect.time - since).toDouble().coerceAtLeast(0.0))
    }

    private fun emitter(): SoundEmitter = SoundEmitter {
        val currentEffect = effect
        when {
            currentEffect == null || currentEffect.isClosed -> SoundEmitterState.Removed
            System.nanoTime() - lastSeen > TIMEOUT -> SoundEmitterState.Removed
            !inWorld -> SoundEmitterState.Listener
            else -> {
                val at = position
                val velocity = Vec3(currentEffect.velocityX.toDouble(), currentEffect.velocityY.toDouble(), currentEffect.velocityZ.toDouble())
                SoundEmitterState.Available(currentEffect.origin.add(at.x.toDouble(), at.y.toDouble(), at.z.toDouble()), velocity)
            }
        }
    }

    private companion object {
        const val MIN_PITCH = 0.01f
        const val TIMEOUT = 250_000_000L
    }
}
