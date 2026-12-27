package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.HollowEngine.MODID
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.EngineAssets

/** Resolve against the active client pack when building a program, including after resource reloads. */
internal fun shaderSource(path: String): String {
    val location = ResourceLocation.fromNamespaceAndPath(MODID, "shaders/$path")
    return EngineAssets.readBytesOrThrow(location, LogicalSide.CLIENT).decodeToString()
}
