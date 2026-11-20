package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scripting.annotations.Attach

/**
 * Referenceable material override attached to a [SceneObject], selecting a named material from the owning
 * model/rig or supplying a direct [MaterialSource].
 */
@Registerable
@Syncable
@Serializable
@SerialName("hollowengine:material")
@EditorName("hollowengine.gui.material_override.name")
@EditorIcon("hollowengine:textures/gui/icons/files/model.svg")
@Attach(SceneObject::class)
data class MaterialOverride(
    @EditorName("hollowengine.gui.material_override.material")
    val material: String = "",
    val source: MaterialSource? = null,
)
