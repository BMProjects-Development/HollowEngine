package ru.hollowhorizon.hollowengine.common.scripting.nodes

import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.IntTag
import net.minecraft.nbt.Tag
import kotlin.test.Test
import kotlin.test.assertEquals

class NodeSectionsTest {
    private class Counter : NodeSection {
        var value = 0
        override fun save(): Tag = IntTag.valueOf(value)
        override fun load(tag: Tag) {
            value = (tag as IntTag).asInt
        }
    }

    @Test
    fun restoresAddonIntoNewActivationWithoutReloadingScriptSections() {
        val sections = NodeSections()
        val script = Counter()
        sections.add("script", script)
        val initial = CompoundTag().apply {
            putInt("script", 1)
            putInt("story", 2)
        }
        val first = Counter()
        sections.activate(initial) { sections.add("story", first) }
        assertEquals(1, script.value)
        assertEquals(2, first.value)
        first.value = 3
        sections.pause()
        first.value = 4
        assertEquals(3, sections.save().getInt("story"))
        script.value = 5
        val second = Counter()
        sections.activate(null) { sections.add("story", second) }
        assertEquals(3, second.value)
        assertEquals(5, script.value)
    }
}
