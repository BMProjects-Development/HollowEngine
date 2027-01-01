package ru.hollowhorizon.hollowengine.client.ui.ide.asset

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.ui.ide.ExplorerGridStates
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AssetManagerStateTest {
    @Test
    fun `keeps independent grid scroll state for each directory`() {
        val grids = ExplorerGridStates()
        val path = "minecraft:recipe"

        assertSame(grids["server:$path"], grids["server:$path"])
        assertFalse(grids["server:$path"] === grids["client:$path"])
        assertFalse(grids["server:$path"] === grids["server:minecraft:tags/item"])
    }

    @Test
    fun `resource filters keep directories navigable and filter files by state`() {
        val directory = AssetEntry.Directory(AssetDirectory("minecraft", "recipe/tools"))
        val hidden = AssetEntry.File(
            AssetFile(ResourceLocation.parse("minecraft:recipe/hidden.json"), "test", AssetResourceState.HIDDEN),
        )
        val untouched = AssetEntry.File(
            AssetFile(ResourceLocation.parse("minecraft:recipe/base.json"), "test", AssetResourceState.UNTOUCHED),
        )

        assertTrue(AssetResourceFilter.HIDDEN.accepts(directory))
        assertTrue(AssetResourceFilter.HIDDEN.accepts(hidden))
        assertFalse(AssetResourceFilter.HIDDEN.accepts(untouched))
    }
}
