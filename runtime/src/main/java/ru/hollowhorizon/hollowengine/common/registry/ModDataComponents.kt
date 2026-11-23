package ru.hollowhorizon.hollowengine.common.registry

import net.minecraft.core.component.DataComponentType
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.HollowEngine

object ModDataComponents : HollowRegistry(HollowEngine.MODID) {
    val PREFAB_ID: DataComponentType<ResourceLocation> by register("prefab_id", autoModel = null) {
        DataComponentType.builder<ResourceLocation>()
            .persistent(ResourceLocation.CODEC)
            .networkSynchronized(ResourceLocation.STREAM_CODEC)
            .build()
    }
}
