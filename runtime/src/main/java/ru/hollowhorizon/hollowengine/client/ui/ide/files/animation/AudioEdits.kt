package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineSegment
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.sounds.MediaSource
import java.util.UUID
import kotlin.math.abs

internal data class LocatedAudio(val track: AnimationAudioTrack, val clip: AudioPlacement)

internal fun AnimationAsset.locateSound(id: String): LocatedAudio? {
    for (track in audio) track.clips.firstOrNull { it.id == id }?.let { return LocatedAudio(track, it) }
    return null
}

internal fun AnimationAsset.withSound(track: AnimationAudioTrack, clip: AudioPlacement): AnimationAsset {
    val existing = audio.firstOrNull { it.target == track.target }
    val others = existing?.clips.orEmpty()
    val row = generateSequence(clip.row) { it + 1 }.first { candidate ->
        others.none {
            it.row == candidate && (it.start == clip.start || it.start < clip.end && clip.start < it.end)
        }
    }
    val updated = (existing ?: track).copy(clips = others + clip.copy(row = row))
    val tracks = if (existing == null) audio + updated else audio.map { if (it === existing) updated else it }
    return copy(audio = tracks, duration = maxOf(duration, clip.end))
}

internal fun AnimationAsset.editSoundTrack(
    owner: SceneAddress, change: (AnimationAudioTrack) -> AnimationAudioTrack,
): AnimationAsset {
    val existing = audio.firstOrNull { it.target == owner }
    val next = change(existing ?: AnimationAudioTrack(owner))
    if (next.target != owner && audio.any { it.target == next.target }) return this
    val keep = next != AnimationAudioTrack(next.target)
    return when {
        existing == null -> if (keep) copy(audio = audio + next) else this
        !keep -> copy(audio = audio - existing)
        else -> copy(audio = audio.map { if (it === existing) next else it })
    }
}

internal fun AnimationAsset.moveSoundTrack(owner: SceneAddress, target: SceneAddress) = editSoundTrack(owner) { track ->
    val origin = when {
        track.origin == AnimationAudioTrack(owner).origin -> AnimationAudioTrack(target).origin
        track.origin.target == owner -> track.origin.copy(target = target)
        else -> track.origin
    }
    track.copy(target = target, origin = origin)
}

internal fun AnimationAsset.withoutSounds(ids: Set<String>) = copy(audio = audio.mapNotNull { track ->
    val rest = track.clips.filterNot { it.id in ids }
    track.copy(clips = rest).takeUnless { rest.isEmpty() && it == AnimationAudioTrack(it.target) }
})

internal fun AnimationAsset.moveSound(id: String, target: SceneAddress): AnimationAsset {
    val item = locateSound(id) ?: return this
    if (item.track.target == target) return this
    return withoutSounds(setOf(id)).withSound(AnimationAudioTrack(target), item.clip)
}

private fun AudioPlacement.keysIn(from: Float, until: Float): List<CurveKey> {
    if (volumeCurve.isEmpty()) return emptyList()
    val curve = AnimCurve(volumeCurve)
    fun edge(time: Float) = CurveKey(time - from, curve.valueAt(time, playback.volume))
    return buildList {
        if (volumeCurve.none { it.time == from }) add(edge(from))
        volumeCurve.filter { it.time in from..until }.forEach { add(it.copy(time = it.time - from)) }
        if (volumeCurve.none { it.time == until }) add(edge(until))
    }
}

internal fun AudioPlacement.edited(segment: TimelineSegment): AudioPlacement {
    val size = length ?: return copy(start = segment.start, row = segment.row)
    val delta = if (size != segment.length && abs(segment.end - end) < EPSILON) segment.start - start else 0f
    val trim = if (source is MediaSource && loopLength == null) segment.trimIn else trimIn
    val shifted = loopLength?.let { (phase + delta * playback.pitch).mod(it) } ?: phase
    return copy(start = segment.start, row = segment.row, length = segment.length, trimIn = trim, phase = shifted,
        volumeCurve = if (size == segment.length) volumeCurve else keysIn(delta, delta + segment.length),
        playback = playback.copy(fadeIn = segment.fadeIn, fadeOut = segment.fadeOut))
}

internal fun AudioPlacement.split(at: Float): List<AudioPlacement> {
    if (source !is MediaSource || at <= start || at >= end) return listOf(this)
    val offset = at - start
    val tail = end - at
    return listOf(
        copy(length = offset, playback = playback.copy(fadeOut = 0f), volumeCurve = keysIn(0f, offset)),
        copy(id = UUID.randomUUID().toString(), start = at, length = tail,
            trimIn = if (loopLength == null) position(offset) else trimIn,
            phase = if (loopLength == null) 0f else (phase + offset * playback.pitch).mod(loopLength),
            playback = playback.copy(fadeIn = 0f), volumeCurve = keysIn(offset, offset + tail)),
    )
}
