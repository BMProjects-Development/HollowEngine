package ru.hollowhorizon.hollowengine.common.vfx

import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.common.playback.PlaybackSection
import ru.hollowhorizon.hollowengine.common.playback.TimelineEvent

@Serializable
data class VfxTrackCurve(
    val channel: Int = 0,
    val visible: Boolean = true,
    val keys: List<VfxKey> = emptyList(),
)

/**
 * Legacy or unresolved animated property track stored on [VfxTimelineSpec] when its target node is missing.
 */
@Serializable
data class VfxTrack(
    val node: String = "",
    val property: VfxProperty = VfxProperty.ENABLED,
    val curves: List<VfxTrackCurve> = emptyList(),
)

@Serializable
data class VfxTimelineSpec(
    val duration: Float = 5f,
    val loop: Boolean = true,
    val tracks: List<VfxTrack> = emptyList(),
    val events: List<TimelineEvent> = emptyList(),
    val sections: List<PlaybackSection> = emptyList(),
) {
    fun track(node: String, property: VfxProperty): VfxTrack? =
        tracks.firstOrNull { it.node == node && it.property == property }

    val isEmpty: Boolean get() = tracks.isEmpty()

    /** Whether any section has rules, so the timeline does not simply run from start to end. */
    val hasRules: Boolean get() = sections.any(PlaybackSection::hasRules)
}
