package ru.hollowhorizon.hollowengine.common.attachments.components

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorAsset
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorHidden
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorModel
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.ModelRig
import ru.hollowhorizon.hollowengine.common.scene.Runtime
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scripting.annotations.Attach

/**
 * References an imported model asset (and optional rig overrides) mounted onto a [SceneObject] or [Entity].
 *
 * On a [SceneObject], the client mounts the imported bone hierarchy under the owning node without
 * serializing the imported bones themselves.
 */
@Registerable
@Attach(Entity::class, SceneObject::class)
@Syncable
@Serializable
@EditorIcon("hollowengine:textures/gui/icons/file_model.svg")
@SerialName("hollowengine:model")
@Runtime(ClientModelMount::class, LogicalSide.CLIENT)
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
