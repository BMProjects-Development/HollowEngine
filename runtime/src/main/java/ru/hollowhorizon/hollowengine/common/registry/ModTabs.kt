package ru.hollowhorizon.hollowengine.common.registry

import net.minecraft.world.item.CreativeModeTab
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.utils.mcTranslate
import ru.hollowhorizon.hollowengine.generated.Lang

object ModTabs : HollowRegistry(HollowEngine.MODID) {
    val HOLLOW_ENGINE: CreativeModeTab by creativeTab("creative_tab") {
        icon { ModItems.NPC_TOOL.defaultInstance }
        title(Lang.ItemGroup.HOLLOWENGINE.mcTranslate)
    }

    val PREFABS: CreativeModeTab by creativeTab("prefabs") {
        icon { ModItems.PREFAB_SPAWN_EGG.defaultInstance }
        title(Lang.ItemGroup.Hollowengine.PREFABS.mcTranslate)
    }
}