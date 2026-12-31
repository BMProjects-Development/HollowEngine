package ru.hollowhorizon.hollowengine.common.attachments.components

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.api.Persistent
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.RequiresExtension
import ru.hollowhorizon.hollowengine.common.scene.RootOnly

@Registerable
@RootOnly
@Persistent
@RequiresExtension(Entity::class)
@Syncable
@SerialName("hollowengine:hide_vanilla_entity_model")
@EditorCategory("hollowengine.gui.component_categories.entities")
@EditorIcon("hollowengine:textures/gui/icons/invisible.svg")
class HideVanillaEntityModelComponent : Component()
