package ru.hollowhorizon.hollowengine.common.attachments.components

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorAsset
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorHidden
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorModel
import ru.hollowhorizon.hollowengine.generated.Assets

/**
 * Legacy serialized model descriptor retained solely for backward-compatible reading and migration
 * of pre-`SceneSource` entity snapshots.
 */
@Serializable
@SerialName("hollowengine:model")
data class Model(
    @EditorModel(DEFAULT)
    @EditorAsset("gltf", "glb", "geo.json", "fbx", "obj", "bbmodel")
    val model: String = DEFAULT,
    @EditorHidden
    val id: String = "model",
) {
    val isEmpty: Boolean get() = model.isBlank()

    companion object {
        const val DEFAULT = Assets.Hollowengine.Models.Entity.PLAYER_MODEL_ID
    }
}
