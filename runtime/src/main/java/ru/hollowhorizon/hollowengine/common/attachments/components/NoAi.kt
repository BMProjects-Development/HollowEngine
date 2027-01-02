package ru.hollowhorizon.hollowengine.common.attachments.components

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.Mob
import ru.hollowhorizon.hollowengine.api.Persistent
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.RequiresExtension
import ru.hollowhorizon.hollowengine.common.scene.RootOnly
import ru.hollowhorizon.hollowengine.common.scene.extensionOrNull
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

@Registerable
@RootOnly
@Persistent
@RequiresExtension(Entity::class)
@SerialName("hollowengine:no_ai")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.ENTITIES)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.LOGIC_ID)
class NoAi : Component() {
    override fun onEnable() = applyToMob(true)

    override fun onDisable() = applyToMob(false)

    private fun applyToMob(disabled: Boolean) {
        val mob = scene.extensionOrNull<Entity>() as? Mob ?: return
        if (!mob.level().isClientSide) mob.isNoAi = disabled
    }
}
