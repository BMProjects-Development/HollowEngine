package ru.hollowhorizon.hollowengine.common.registry

import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.api.AutoModelType
import ru.hollowhorizon.hollowengine.common.items.NpcTool
import ru.hollowhorizon.hollowengine.common.items.PrefabSpawnEggItem

object ModItems : HollowRegistry(HollowEngine.MODID) {
    val NPC_TOOL by register("npc_tool", AutoModelType.HANDHELD) { NpcTool() }
    val PREFAB_SPAWN_EGG by register("prefab_spawn_egg", autoModel = null) { PrefabSpawnEggItem() }
}