package ru.hollowhorizon.hollowengine.common.attachments.components

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import kotlinx.serialization.Serializable
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityDimensions
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.api.componentOrNull
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorDescription
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorRange
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.RequiresExtension
import ru.hollowhorizon.hollowengine.common.scene.RootOnly

private const val LANG = "hollowengine.component.hollowengine.entity.body"

/** What an entity's own box does to the entities it meets. */
@Serializable
enum class BodyMode {
    /** Nothing: they pass through each other. */
    @EditorName("$LANG.mode.empty")
    EMPTY,

    /** They shove each other apart, the way mobs do. */
    @EditorName("$LANG.mode.pushing")
    PUSHING,

    /** It stops them and can be stood on, like a boat. */
    @EditorName("$LANG.mode.blocking")
    BLOCKING,
}

@Serializable
enum class BodyRotation {
    @EditorName("$LANG.rotation.default")
    DEFAULT,
    @EditorName("$LANG.rotation.yaw")
    YAW,
    @EditorName("$LANG.rotation.locked")
    LOCKED,
}

@Registerable
@RootOnly
@RequiresExtension(Entity::class)
@Syncable
@SerialName("hollowengine:entity/body")
@EditorCategory("hollowengine.gui.component_categories.entities")
@EditorIcon("hollowengine:textures/gui/icons/general.svg")
class BodyComponent(
    @EditorDescription("$LANG.mode.hint")
    var mode: BodyMode = BodyMode.PUSHING,
    @EditorDescription("$LANG.pushable.hint")
    var pushable: Boolean = true,
    @EditorDescription("$LANG.width.hint")
    @EditorRange(min = 0.0)
    var width: Float = 0f,
    @EditorDescription("$LANG.height.hint")
    @EditorRange(min = 0.0)
    var height: Float = 0f,
    var rotation: BodyRotation = BodyRotation.DEFAULT,
) : Component() {
    val hasSize: Boolean get() = width > 0f && height > 0f

    /** Whether others move it: walking into a blocking body pushes it along, an empty one is never met. */
    val isMovedByOthers: Boolean get() = pushable && mode != BodyMode.EMPTY

    /** [vanilla] resized to this body, the eyes kept at the same share of the height. */
    fun resize(vanilla: EntityDimensions): EntityDimensions {
        if (!hasSize) return vanilla
        val eyes = if (vanilla.height() > 0f) vanilla.eyeHeight() / vanilla.height() else DEFAULT_EYE_SHARE
        return EntityDimensions.scalable(width, height).withEyeHeight(height * eyes)
    }

    companion object {
        const val DEFAULT_EYE_SHARE = 0.85f
    }
}

/** The body component of this entity, read without creating any attachments for it. */
val Entity.bodyComponent: BodyComponent?
    get() = componentOrNull()
