package ru.hollowhorizon.hollowengine.api.schema

import net.minecraft.nbt.CompoundTag
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.common.scene.Component
import kotlin.test.assertEquals

class ComponentCodecTest {
    @SchemaType
    private class Note(var text: String = "") : Component(), ComponentDataUpgrade {
        override fun upgradeFields(data: CompoundTag): CompoundTag {
            if (!data.contains("message")) return data
            return data.copy().apply {
                putString("text", getString("message"))
                remove("message")
            }
        }
    }

    @Test
    fun `restore decodes upgraded fields and leaves shared input reusable`() {
        val codec = ComponentCodec(Note::class.java)
        val data = CompoundTag().apply { putString("message", "old") }
        val original = data.copy()
        repeat(2) {
            val note = Note()
            codec.restore(note, data)
            assertEquals("old", note.text)
            codec.restore(note, codec.save(Note("current")))
            assertEquals("current", note.text)
        }
        assertEquals(original, data)
    }
}
