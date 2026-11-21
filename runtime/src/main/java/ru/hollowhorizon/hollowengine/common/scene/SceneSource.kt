package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * External asset or prefab linked to a [SceneObject].
 *
 * The source expands its imported children and default components into the owning node without baking them
 * into saves; only the source reference and instance overrides are persisted.
 */
@Serializable
sealed interface SceneSource {
    val location: String

    /** A 3D model asset (`.gltf`, `.glb`, `.bbmodel`, `.fbx`, `.obj`, `.geo.json`). */
    @Serializable
    @SerialName("model")
    data class Model(override val location: String) : SceneSource

    /** A reusable `.prefab` linked by ResourceLocation so edits and resource reloads update instances. */
    @Serializable
    @SerialName("prefab")
    data class Prefab(override val location: String) : SceneSource
}
