package ru.hollowhorizon.hollowengine.common.ui.scene

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.client.ui.style.UiGradientStop
import ru.hollowhorizon.hollowengine.client.ui.style.UiShadow
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ColorSerializationTest {
    @Test
    fun `JSON gradient stops read long channel names and write short ones`() {
        val codec = UiGradientStop.serializer()
        val source = """{"offset":0.5,"color":{"red":0.1,"green":0.2,"blue":0.3,"alpha":0.4}}"""
        val stop = Json.decodeFromString(codec, source)
        assertEquals(UiGradientStop(0.5f, Color(0.1f, 0.2f, 0.3f, 0.4f)), stop)

        val saved = Json.encodeToJsonElement(codec, stop).jsonObject
        assertEquals(setOf("r", "g", "b", "a"), saved.getValue("color").jsonObject.keys)
        assertEquals(stop, Json.decodeFromJsonElement(codec, saved))
    }

    @Test
    fun `NBT shadows read long channel names and prefer canonical keys`() {
        val color = CompoundTag().apply {
            putFloat("red", 0.1f)
            putFloat("green", 0.2f)
            putFloat("blue", 0.3f)
            putFloat("alpha", 0.4f)
        }
        val source = CompoundTag().apply { put("color", color) }
        val codec = UiShadow.serializer()
        val shadow = NBTFormat.deserialize(codec, source)
        assertEquals(Color(0.1f, 0.2f, 0.3f, 0.4f), shadow.color)

        val saved = assertIs<CompoundTag>(NBTFormat.serialize(codec, shadow))
        assertEquals(setOf("r", "g", "b", "a"), saved.getCompound("color").allKeys)
        assertEquals(shadow, NBTFormat.deserialize(codec, saved))

        color.putFloat("r", 0.5f)
        color.remove("alpha")
        assertEquals(Color(0.5f, 0.2f, 0.3f), NBTFormat.deserialize(codec, source).color)
    }
}
