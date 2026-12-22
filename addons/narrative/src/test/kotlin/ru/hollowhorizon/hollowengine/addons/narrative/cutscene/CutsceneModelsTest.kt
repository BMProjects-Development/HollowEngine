package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.common.scene.PrefabOp
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import kotlin.test.Test
import kotlin.test.assertEquals

class CutsceneModelsTest {
    @Test
    fun `model discovery follows nested prefabs once and includes source overrides`() {
        val hero = "test:models/hero.gltf"
        val prop = "test:models/prop.geo.json"
        val nested = ScenePrefab.of(base = hero, ops = listOf(
            PrefabOp.AddNode(name = "Self", source = "test:stage"),
            PrefabOp.SetSource(listOf("Hand"), prop),
        ))
        val stage = ScenePrefab.of(ops = listOf(
            PrefabOp.AddNode(name = "One", source = "test:stage"),
            PrefabOp.AddNode(name = "Two", source = "test:stage"),
        ))
        val reads = mutableListOf<ResourceLocation>()
        val models = stage.cutsceneModels { reads += it; nested }
        assertEquals(listOf(ResourceLocation.parse("test:stage")), reads)
        assertEquals(setOf(ResourceLocation.parse(hero), ResourceLocation.parse(prop)), models)
    }
}
