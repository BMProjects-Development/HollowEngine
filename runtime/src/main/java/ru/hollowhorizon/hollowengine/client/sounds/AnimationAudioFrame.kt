package ru.hollowhorizon.hollowengine.client.sounds

import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.sounds.SoundMode
import ru.hollowhorizon.hollowengine.common.sounds.SoundPlayback
import ru.hollowhorizon.hollowengine.common.sounds.SoundSource
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import kotlin.math.abs

internal data class AudioKey(val path: List<String>, val clip: String)

/** Detached on the pose thread. No scene objects or UI state are read by playback callbacks. */
internal data class AudioSample(
    val key: AudioKey, val source: SoundSource, val playback: SoundPlayback, val point: Vec3?,
    val seconds: Float, val triggers: Int, val natural: Boolean, val active: Boolean, val region: AudioRegion?, val fadingIn: Boolean,
)

internal class AnimationAudioFrame(private val audible: (SceneAddress) -> Boolean) {
    val samples = mutableListOf<AudioSample>()
    private val ancestors = mutableListOf<AnimationAsset>()

    fun sample(
        root: SceneObject?, asset: AnimationAsset, time: Float?, weight: Float, speed: Float,
        spans: List<AudioSpan>, path: List<String> = emptyList(),
    ) {
        for (track in asset.audio) {
            val muted = path.isEmpty() && !audible(track.target)
            val gain = track.volume * if (track.followWeight) weight else 1f
            for (clip in track.clips) {
                val event = clip.source is SoundSource.Event
                // Already playing one-shots still need a silent update when their track is muted.
                if (muted && !event) continue
                val triggers = if (event && !muted) spans.count { it.crosses(clip.start) } else 0
                val active = time != null && time >= clip.start && (clip.length == null || time < clip.end)
                if (!active && triggers == 0) continue
                val origin = clip.origin ?: track.origin
                val point = if (origin.target == null) null else position(root, origin)
                val available = origin.target == null || point != null
                val local = ((time ?: clip.start) - clip.start).coerceAtLeast(0f)
                val settings = clip.playback
                val volume = if (available && !muted) gain * clip.gain(local) else 0f
                val pitch = settings.pitch * abs(speed)
                val playback = settings.copy(
                    volume = volume, pitch = pitch.coerceAtLeast(0.01f),
                    fadeIn = 0f, fadeOut = if (clip.length == null) settings.fadeOut else 0f,
                    mode = if (point == null) SoundMode.GLOBAL else SoundMode.SPATIAL,
                )
                val region = if (event) null else AudioRegion(clip.trimIn.toDouble(),
                    clip.phase + requireNotNull(clip.length).toDouble() * settings.pitch, clip.loopLength?.toDouble())
                samples += AudioSample(AudioKey(path, clip.id), clip.source, playback, point,
                    clip.trimIn + clip.phase + local * settings.pitch, triggers, clip.length == null, active, region,
                    available && gain > 0f && local < settings.fadeIn)
            }
        }
        if (path.size >= AnimationNla.MAX_NESTING_DEPTH || asset.clips.isEmpty()) return
        ancestors.add(asset)
        for (row in asset.clips.groupBy { it.row }.values) {
            val evaluated = time?.let { AnimationNla.evaluateRow(row, it) }.orEmpty()
            for (placement in row) {
                if ((time == null || time < placement.start || time > placement.end) &&
                    spans.none { minOf(it.from, it.to) <= placement.end && maxOf(it.from, it.to) >= placement.start }) continue
                val address = placement.target
                val child = when {
                    address == null || address.isSelfRoot -> root
                    address.isScene -> if (address.isExternal) root?.scene?.context?.resolveExternalScene(address.owner!!) else root
                    else -> root?.resolveAddress(address)
                }
                val nested = placement.boundClip ?: ModelAnimations.resolve(
                    placement.clip, ModelAnimations.owner(child) ?: asset.previewTarget.takeIf(String::isNotBlank), client = true
                ) ?: continue
                val audio = nested.asset ?: continue
                if (audio.audio.isEmpty() && audio.clips.isEmpty() || ancestors.any { it === audio }) continue
                val local = time?.let { placement.localTimeAt(it, nested.duration) }
                val intervals = buildList { for (span in spans) span.nested(placement, nested.duration, ::add) }
                if (local == null && intervals.isEmpty()) continue
                val contribution = evaluated.firstOrNull { it.placement === placement }?.weight
                    ?: if (local == null) placement.weight else 0f
                sample(child, audio, local, weight * contribution, speed * placement.safeSpeed,
                    intervals, path + placement.id)
            }
        }
        ancestors.removeAt(ancestors.lastIndex)
    }

    private fun position(root: SceneObject?, origin: AudioOrigin): Vec3? {
        val target = origin.target ?: return null
        if (root == null || root.isRemoved || root.scene.isClosed) return null
        val world = if (target.isScene) {
            val scene = target.owner?.let { root.scene.context.resolveExternalOwner(it) ?: return null } ?: root.scene
            scene.context.worldSpace().toWorld(origin.offset)
        } else {
            val node = root.resolveAddress(target)?.takeIf { it.isActive } ?: return null
            val local = node.worldTransform.transform(origin.offset, 1f, MutableVec3f())
            node.scene.context.worldSpace().toWorld(local)
        }
        return if (world.isFinite) Vec3(world.x, world.y, world.z) else null
    }
}
