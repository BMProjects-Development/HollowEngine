package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.scene.ClientModelArmature
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorHidden
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.SharedTemplateComponent
import ru.hollowhorizon.hollowengine.common.scene.Runtime
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.nio.charset.StandardCharsets
import java.util.*

/**
 * Binds an imported model prefab's live [SceneObject] bone nodes to the shared binary [Model] asset
 * (animations, skinning, materials, and morph targets).
 */
@Registerable
@Syncable
@SerialName("hollowengine:model_armature")
@EditorHidden
@Runtime(ClientModelArmature::class, LogicalSide.CLIENT)
@Runtime(ServerModelArmature::class, LogicalSide.SERVER)
open class ModelArmature(var model: String = "") : Component(), SharedTemplateComponent {
    companion object {
        val TYPE_ID = "hollowengine:model_armature".rl
        val COMPONENT_ID: UUID =
            UUID.nameUUIDFromBytes("hollowengine:model_armature".toByteArray(StandardCharsets.UTF_8))
    }
}

internal fun SceneObject.hasModelArmature(): Boolean = components.values.any { it is ModelArmature }
