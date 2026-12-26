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

/** Converts older field layouts before decoding. The supplied tag may be shared by multiple instances. */
internal interface ComponentDataUpgrade {
    fun upgradeFields(data: CompoundTag): CompoundTag
}

/** A projection of the same cells. Decode all fields before modifying a live instance. */
class ComponentCodec<T : Any>(
    serialName: String,
    val fields: List<SchemaField>,
    classAnnotations: List<Annotation>,
    private val create: (() -> T)?,
) : KSerializer<T> {
    constructor(serialName: String, fields: List<SchemaField>, create: (() -> T)? = null) :
        this(serialName, fields, emptyList(), create)

    override val descriptor = buildClassSerialDescriptor(serialName) {
        annotations = classAnnotations
        for (field in fields) {
            element(field.key, checkNotNull(field.codec).descriptor, annotations = field.annotations, isOptional = true)
        }
    }

    override fun serialize(encoder: Encoder, value: T) = encode(encoder, null, (value as GeneratedAccess)::heRead)

    private fun encode(encoder: Encoder, selected: Set<String>?, source: SchemaValues) {
        encoder.encodeStructure(descriptor) {
            fields.forEachIndexed { index, field ->
                if (selected != null && field.key !in selected) return@forEachIndexed
                val stored = source.value(field.index)
                encodeSerializableElement(descriptor, index, checkNotNull(field.codec), stored)
            }
        }
    }

    fun createInstance(): T = checkNotNull(create) { "A state projection requires an existing owner" }.invoke()

    override fun deserialize(decoder: Decoder): T = createInstance().also { decode(decoder, it) }

    private fun decode(decoder: Decoder, target: Any) {
        val access = target as GeneratedAccess
        for ((index, value) in read(decoder)) access.heAssign(index, value)
    }

    private fun read(decoder: Decoder): Map<Int, Any?> {
        val changes = linkedMapOf<Int, Any?>()
        decoder.decodeStructure(descriptor) {
            while (true) {
                val index = decodeElementIndex(descriptor)
                if (index == CompositeDecoder.DECODE_DONE) break
                val field = fields[index]
                changes[field.index] = decodeSerializableElement(descriptor, index, checkNotNull(field.codec))
            }
        }
        return changes
    }

    internal fun readFields(tag: CompoundTag): Map<Int, Any?> =
        NBTFormat.deserialize(object : DeserializationStrategy<Map<Int, Any?>> {
            override val descriptor = this@ComponentCodec.descriptor
            override fun deserialize(decoder: Decoder) = read(decoder)
        }, tag)

    fun restore(target: Any, tag: CompoundTag) {
        val fields = (target as? ComponentDataUpgrade)?.upgradeFields(tag) ?: tag
        applyFields(target, fields)
    }

    /** Apply current-schema fields. A sparse update omits unchanged fields, so snapshot migrations must not run. */
    internal fun applyFields(target: Any, fields: CompoundTag) {
        val access = target as GeneratedAccess
        for ((index, value) in readFields(fields)) access.heAssign(index, value)
    }

    fun save(value: T, selected: Set<String>?, source: SchemaValues? = null, format: NBTFormat = NBTFormat): CompoundTag =
        saveFields(selected, source ?: SchemaValues((value as GeneratedAccess)::heRead), format)

    internal fun saveFields(selected: Set<String>?, source: SchemaValues, format: NBTFormat = NBTFormat): CompoundTag =
        format.serialize(object : SerializationStrategy<SchemaValues> {
            override val descriptor = this@ComponentCodec.descriptor
            override fun serialize(encoder: Encoder, value: SchemaValues) = encode(encoder, selected, value)
        }, source) as CompoundTag

    fun save(value: T): CompoundTag = NBTFormat.serialize(this, value) as CompoundTag

    companion object {
        operator fun <T : Any> invoke(type: Class<T>): ComponentCodec<T> {
            val schema = ComponentSchema.forClass(type)
            val ctor = type.getDeclaredConstructor().apply { isAccessible = true }
            return ComponentCodec(type.name, schema.configuration, schema.annotations) { ctor.newInstance() }
        }
    }
}
