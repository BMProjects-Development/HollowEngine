package ru.hollowhorizon.hollowengine.client.vfx

import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.sounds.SoundEmitter
import ru.hollowhorizon.hollowengine.client.sounds.SoundEmitterState
import ru.hollowhorizon.hollowengine.client.sounds.SyncedSound
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.sounds.SoundMode
import ru.hollowhorizon.hollowengine.common.sounds.SoundSource
import ru.hollowhorizon.hollowengine.common.vfx.VfxSoundSpec
import java.util.UUID

/**
 * Plays the sound of a [VfxSoundSpec] node from where the node is, timed from when it turned on.
 */
class VfxSoundNode(
    owner: SceneObject,
    componentId: UUID,
    spec: VfxSoundSpec,
) : VfxBehaviorComponent<VfxSoundSpec>(owner, componentId, spec) {
    private var volume: VfxFloatSampler = VfxSamplers.scalar(spec.volume, expressions, 1f, VfxRangeMode.PER_PARTICLE)
    private var pitch: VfxFloatSampler = VfxSamplers.scalar(spec.pitch, expressions, 1f, VfxRangeMode.PER_PARTICLE)
    private var source: SoundSource? = null
    private var inWorld: Boolean = false
    private var sound: SyncedSound? = null

    private var since = Float.NaN
    private var lastFrame = Long.MIN_VALUE
    private var lastSeen = 0L

    private var boundSource: String = ""

    override fun requiresFullRebind(paths: Set<SchemaPath>?): Boolean =
        boundSource != spec.source

    override fun onParametersChanged() {
        volume = VfxSamplers.scalar(spec.volume, expressions, 1f, VfxRangeMode.PER_PARTICLE)
        pitch = VfxSamplers.scalar(spec.pitch, expressions, 1f, VfxRangeMode.PER_PARTICLE)
    }

    override fun onBind() {
        val host = runtime ?: return
        if (host.offscreen) return
        boundSource = spec.source
        volume = VfxSamplers.scalar(spec.volume, expressions, 1f, VfxRangeMode.PER_PARTICLE)
        pitch = VfxSamplers.scalar(spec.pitch, expressions, 1f, VfxRangeMode.PER_PARTICLE)
        source = spec.source.takeIf(String::isNotBlank)?.let { text ->
            runCatching { SoundSource.parse(text) }
                .onFailure { HollowEngine.LOGGER.error("Invalid sound '{}' in effect {}", text, host.asset, it) }
                .getOrNull()
        }
        val nextInWorld = host.environment is VfxWorldEnvironment
        if (sound == null || inWorld != nextInWorld) {
            sound?.close()
            inWorld = nextInWorld
            sound = if (inWorld) SyncedSound() else SyncedSound("hollowengine:vfx-preview/${host.asset}/$key")
        }
    }

    override fun update(dt: Float) {
        val host = runtime ?: return
        val active = isNodeActive
        if (active && since.isNaN()) since = host.time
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
        val host = runtime ?: return
        val activeSound = sound ?: return
        if (since.isNaN() || host.isPaused || host.isStopping) {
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
        activeSound.update(source, playback, emitter(), (host.time - since).toDouble().coerceAtLeast(0.0))
    }

    private fun emitter(): SoundEmitter = SoundEmitter {
        val host = runtime
        when {
            host == null || host.isClosed -> SoundEmitterState.Removed
            System.nanoTime() - lastSeen > TIMEOUT -> SoundEmitterState.Removed
            !inWorld -> SoundEmitterState.Listener
            else -> {
                val at = position
                val velocity = Vec3(host.velocityX.toDouble(), host.velocityY.toDouble(), host.velocityZ.toDouble())
                SoundEmitterState.Available(host.origin.add(at.x.toDouble(), at.y.toDouble(), at.z.toDouble()), velocity)
            }
        }
    }

    private companion object {
        const val MIN_PITCH = 0.01f
        const val TIMEOUT = 250_000_000L
    }
}
