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
import ru.hollowhorizon.hollowengine.common.scene.FormerlyOnRoot
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.extensionOrNull

@Registerable
@FormerlyOnRoot
@Persistent
@RequiresExtension(Scene::class, Entity::class)
@SerialName("hollowengine:no_ai")
@EditorCategory("hollowengine.gui.component_categories.entities")
@EditorIcon("hollowengine:textures/gui/icons/logic.svg")
class NoAi : Component() {
    override fun onEnable() = applyToMob(true)

    override fun onDisable() = applyToMob(false)

    private fun applyToMob(disabled: Boolean) {
        val mob = scene.extensionOrNull<Entity>() as? Mob ?: return
        if (!mob.level().isClientSide) mob.isNoAi = disabled
    }
}
