package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab

sealed interface CutsceneResource {
    val duration: Float
}

/** The document owns its timeline. Actors, clocks and viewer state belong to a run. */
@Serializable
data class CutsceneAsset(
    val scene: ScenePrefab = ScenePrefab.empty(),
    val animation: AnimationAsset = AnimationAsset(duration = 5f),
    val placement: CutscenePlacement = CutscenePlacement(),
    val playerBackground: Boolean = true,
) : CutsceneResource {
    override val duration get() = animation.duration

    init {
        require(duration.isFinite() && duration >= 0f) { "Invalid cutscene duration: $duration" }
    }
}
