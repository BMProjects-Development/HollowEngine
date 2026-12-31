package ru.hollowhorizon.hollowengine.common.textures

import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SealedClassSerializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import net.minecraft.nbt.StringTag
import ru.hollowhorizon.hollowengine.common.utils.nbt.ICanDecodeTag
import ru.hollowhorizon.hollowengine.common.utils.nbt.ICanEncodeTag
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat

/** Store asset names as strings and component outputs as structured values in scene data. */
@OptIn(InternalSerializationApi::class)
internal object TextureBindingSerializer : KSerializer<TextureSource> {
    private val source = SealedClassSerializer(
        checkNotNull(TextureSource::class.qualifiedName), TextureSource::class,
        arrayOf(TextureSource.Asset::class, TextureSource.Output::class),
        arrayOf(TextureSource.Asset.serializer(), TextureSource.Output.serializer()),
    )
    override val descriptor = source.descriptor

    override fun serialize(encoder: Encoder, value: TextureSource) {
        if (encoder is ICanEncodeTag && value is TextureSource.Asset) encoder.encodeString(value.location)
        else source.serialize(encoder, value)
    }

    override fun deserialize(decoder: Decoder): TextureSource {
        if (decoder !is ICanDecodeTag) return source.deserialize(decoder)
        val tag = decoder.decodeTag()
        return if (tag is StringTag) TextureSource.Asset(tag.asString) else NBTFormat.deserialize(source, tag)
    }
}
