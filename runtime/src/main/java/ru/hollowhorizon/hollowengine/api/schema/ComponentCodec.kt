package ru.hollowhorizon.hollowengine.api.schema

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.encoding.decodeStructure
import kotlinx.serialization.encoding.encodeStructure
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat

/** A projection of the same cells. Decode all fields before modifying a live instance. */
class ComponentCodec<T : Any>(
    serialName: String,
    val fields: List<SchemaField>,
    private val create: (() -> T)? = null,
) : KSerializer<T> {
    override val descriptor = buildClassSerialDescriptor(serialName) {
        for (field in fields) {
            element(field.key, checkNotNull(field.codec).descriptor, annotations = field.annotations, isOptional = true)
        }
    }

    override fun serialize(encoder: Encoder, value: T) = encode(encoder, value, null)

    private fun encode(encoder: Encoder, value: T, selected: Set<String>?) {
        val access = value as GeneratedAccess
        encoder.encodeStructure(descriptor) {
            fields.forEachIndexed { index, field ->
                if (selected != null && field.key !in selected) return@forEachIndexed
                encodeSerializableElement(descriptor, index, checkNotNull(field.codec), access.heRead(field.index))
            }
        }
    }

    fun createInstance(): T = checkNotNull(create) { "A state projection requires an existing owner" }.invoke()

    override fun deserialize(decoder: Decoder): T = createInstance().also { decode(decoder, it) }

    private fun decode(decoder: Decoder, target: Any) {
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
        for ((index, value) in changes) access.heAssign(index, value)
    }

    fun restore(target: Any, tag: CompoundTag) {
        NBTFormat.deserialize(object : DeserializationStrategy<Unit> {
            override val descriptor = this@ComponentCodec.descriptor
            override fun deserialize(decoder: Decoder) = decode(decoder, target)
        }, tag)
    }

    fun save(value: T, selected: Set<String>): CompoundTag =
        NBTFormat.serialize(object : SerializationStrategy<T> {
            override val descriptor = this@ComponentCodec.descriptor
            override fun serialize(encoder: Encoder, value: T) = encode(encoder, value, selected)
        }, value) as CompoundTag

    fun save(value: T): CompoundTag = NBTFormat.serialize(this, value) as CompoundTag

    companion object {
        operator fun <T : Any> invoke(type: Class<T>): ComponentCodec<T> {
            val schema = ComponentSchema.forClass(type)
            val ctor = type.getDeclaredConstructor().apply { isAccessible = true }
            return ComponentCodec(type.name, schema.configuration) { ctor.newInstance() }
        }
    }
}
