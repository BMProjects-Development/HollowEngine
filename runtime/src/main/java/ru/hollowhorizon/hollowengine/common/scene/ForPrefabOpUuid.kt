package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.KSerializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import net.minecraft.nbt.IntArrayTag
import net.minecraft.nbt.NbtUtils
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import ru.hollowhorizon.hollowengine.common.utils.nbt.ICanDecodeTag
import ru.hollowhorizon.hollowengine.common.utils.nbt.ICanEncodeTag
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import java.util.UUID

/** Accepts the old UUID compound and Minecraft's UUID int array in prefab assets. */
internal object ForPrefabOpUuid : KSerializer<UUID> {
    override val descriptor = ForUuid.descriptor

    override fun serialize(encoder: Encoder, value: UUID) {
        if (encoder is ICanEncodeTag && !encoder.encodeDefaults) encoder.encodeTag(NbtUtils.createUUID(value))
        else ForUuid.serialize(encoder, value)
    }

    override fun deserialize(decoder: Decoder): UUID {
        if (decoder !is ICanDecodeTag) return ForUuid.deserialize(decoder)
        val tag = decoder.decodeTag()
        return if (tag is IntArrayTag) NbtUtils.loadUUID(tag) else NBTFormat.deserialize(ForUuid, tag)
    }
}
