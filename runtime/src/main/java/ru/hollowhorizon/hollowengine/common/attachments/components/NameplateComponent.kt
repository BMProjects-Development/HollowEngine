package ru.hollowhorizon.hollowengine.common.attachments.components

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import kotlinx.serialization.Serializable
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.api.Persistent
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.api.componentOrNull
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.RequiresExtension
import ru.hollowhorizon.hollowengine.common.scene.RootOnly
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

@Serializable
enum class NameplateMode {
    HIDDEN,
    SHOW,
    SHOW_ON_HOVER,
}

@Registerable
@RootOnly
@RequiresExtension(Entity::class)
@Syncable
@SerialName("hollowengine:entity/nameplate")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.ENTITIES)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.View.TEXT_ID)
class NameplateComponent(@Persistent var mode: NameplateMode = NameplateMode.SHOW) : Component()

val Entity.nameplateComponent: NameplateComponent?
    get() = componentOrNull()
