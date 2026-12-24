package ru.hollowhorizon.hollowengine.common.animation

import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.sounds.SoundPlayback
import ru.hollowhorizon.hollowengine.common.sounds.SoundSource
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.UUID

/** A null target is a non-spatial source. The offset is in the target's local coordinates. */
@Serializable
data class AudioOrigin(val target: SceneAddress? = null, val offset: Vec3f = Vec3f.ZERO)

@Serializable
data class AnimationAudioTrack(
    override val target: SceneAddress = SceneAddress.self(),
    val clips: List<AudioPlacement> = emptyList(),
    val volume: Float = 1f,
    val followWeight: Boolean = true,
    val origin: AudioOrigin = AudioOrigin(target.takeUnless { it.isSelfRoot }),
) : AnimationTarget {
    init { require(volume.isFinite() && volume >= 0f) }

    fun remap(move: (SceneAddress) -> SceneAddress): AnimationAudioTrack {
        fun AudioOrigin.moved() = copy(target = target?.let(move))
        return copy(target = move(target), origin = origin.moved(), clips = clips.map { it.copy(origin = it.origin?.moved()) })
    }
}

/** Times are seconds. An event without a length rings out. A null origin inherits the track's source. */
@Serializable
data class AudioPlacement(
    val source: SoundSource,
    val id: String = UUID.randomUUID().toString(),
    val row: Int = 0,
    val start: Float = 0f,
    val length: Float? = null,
    val trimIn: Float = 0f,
    val loopLength: Float? = null,
    val phase: Float = 0f,
    val playback: SoundPlayback = SoundPlayback(doppler = 0f),
    val origin: AudioOrigin? = null,
    val volumeCurve: List<CurveKey> = emptyList(),
) {
    init {
        require(start.isFinite() && start >= 0 && row >= 0)
        require(length?.let { it.isFinite() && it > 0 } ?: (source is SoundSource.Event))
        require(trimIn.isFinite() && trimIn >= 0 && phase.isFinite() && phase >= 0)
        require(loopLength == null || loopLength.isFinite() && loopLength > 0)
    }

    val end get() = start + (length ?: 0f)

    fun position(local: Float): Float {
        val elapsed = phase + local * playback.pitch
        return trimIn + (loopLength?.let { elapsed.mod(it) } ?: elapsed)
    }

    fun gain(local: Float): Float {
        val volume = if (volumeCurve.isEmpty()) playback.volume else
            AnimCurve(volumeCurve).valueAt(local, playback.volume).coerceAtLeast(0f)
        val fadeIn = if (playback.fadeIn <= 0f) 1f else (local / playback.fadeIn).coerceIn(0f, 1f)
        val fadeOut = if (length == null || playback.fadeOut <= 0f) 1f else
            ((length - local) / playback.fadeOut).coerceIn(0f, 1f)
        return volume * fadeIn * fadeOut
    }
}
