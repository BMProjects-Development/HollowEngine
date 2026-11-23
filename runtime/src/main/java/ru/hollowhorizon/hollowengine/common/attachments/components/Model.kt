package ru.hollowhorizon.hollowengine.common.attachments.components

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorAsset
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorHidden
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorModel
import ru.hollowhorizon.hollowengine.common.models.ModelRig

/**
 * Legacy serialized model descriptor retained solely for backward-compatible reading and migration
 * of pre-`SceneSource` entity snapshots and `.rig` assets.
 */
@Serializable
@SerialName("hollowengine:model")
data class Model(
    @EditorModel(DEFAULT)
    @EditorAsset("gltf", "glb", "geo.json", "fbx", "obj", "bbmodel")
    val model: String = DEFAULT,
    @EditorHidden
    val rig: ModelRig = ModelRig.EMPTY,
    @EditorHidden
    val id: String = "model",
) {
    val isEmpty: Boolean get() = model.isBlank()

    companion object {
        const val DEFAULT = "hollowengine:models/entity/player_model.gltf"
    }
}
