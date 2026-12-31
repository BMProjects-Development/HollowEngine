package ru.hollowhorizon.hollowengine.common.utils.nbt

import kotlinx.serialization.Serializable
import net.minecraft.nbt.ByteTag
import net.minecraft.nbt.CompoundTag
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class NullableScalarTest {
    @Serializable
    private data class Flags(
        val override: Boolean?,
        val code: Byte?,
        val enabled: Boolean,
        val values: List<Boolean?>,
    )

    @Test
    fun `nullable true and byte one stay distinct from legacy null tags`() {
        val codec = Flags.serializer()
        val flags = Flags(true, 1, true, listOf(null, false, true))
        val data = assertIs<CompoundTag>(NBTFormat.serialize(codec, flags))
        assertEquals(flags, NBTFormat.deserialize(codec, data))
        assertIs<ByteTag>(data.get("enabled"))
        data.putByte("override", NbtFormatNull)
        data.putByte("code", NbtFormatNull)
        assertEquals(flags.copy(override = null, code = null), NBTFormat.deserialize(codec, data))
    }
}
