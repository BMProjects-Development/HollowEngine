package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab

/** The document owns its timeline. Actors, clocks and viewer state belong to a run. */
@Serializable
data class CutsceneAsset(
    val scene: ScenePrefab = ScenePrefab.empty(),
    val animation: AnimationAsset = AnimationAsset(duration = 5f),
    val placement: CutscenePlacement = CutscenePlacement(),
    val playerBackground: Boolean = true,
    val participants: List<CutsceneLandmark> = emptyList(),
) {
    val duration get() = animation.duration

    init {
        require(participants.distinctBy { it.uuid }.size == participants.size) { "Duplicate participant UUID" }
        require(duration.isFinite() && duration >= 0f) { "Invalid cutscene duration: $duration" }
    }
}
