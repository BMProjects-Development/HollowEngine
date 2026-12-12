package ru.hollowhorizon.hollowengine.api.schema

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.encoding.decodeStructure
import kotlinx.serialization.encoding.encodeStructure
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat

/** A projection of the same cells. Decode all fields before modifying a live instance. */
internal class ComponentCodec<T : Any>(
    serialName: String,
    val fields: List<SchemaField>,
    private val create: (() -> T)? = null,
) : KSerializer<T> {
    override val descriptor = buildClassSerialDescriptor(serialName) {
        for (field in fields) element(field.key, checkNotNull(field.codec).descriptor, isOptional = true)
    }

    override fun serialize(encoder: Encoder, value: T) {
        val access = value as GeneratedAccess
        encoder.encodeStructure(descriptor) {
            fields.forEachIndexed { index, field ->
                encodeSerializableElement(descriptor, index, checkNotNull(field.codec), access.heRead(field.index))
            }
        }
    }

    override fun deserialize(decoder: Decoder): T =
        checkNotNull(create) { "A state projection requires an existing owner" }.invoke().also { decode(decoder, it) }

    private fun decode(decoder: Decoder, target: T) {
        val access = target as GeneratedAccess
        val changes = linkedMapOf<Int, Any?>()
        decoder.decodeStructure(descriptor) {
            while (true) {
                val index = decodeElementIndex(descriptor)
                if (index == CompositeDecoder.DECODE_DONE) break
                val field = fields[index]
                changes[field.index] = decodeSerializableElement(descriptor, index, checkNotNull(field.codec))
            }
        }
        val binding = access.heBinding()
        if (binding == null) {
            for ((index, value) in changes) access.heValue(index).assignExact(value)
        } else {
            for ((index, value) in changes) binding.write(index, value, immediate = true, persist = false)
        }
    }

    fun restore(target: T, tag: CompoundTag) {
        NBTFormat.deserialize(object : DeserializationStrategy<Unit> {
            override val descriptor = this@ComponentCodec.descriptor
            override fun deserialize(decoder: Decoder) = decode(decoder, target)
        }, tag)
    }

    fun save(value: T): CompoundTag = NBTFormat.serialize(this, value) as CompoundTag
}
