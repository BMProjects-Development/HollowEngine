package ru.hollowhorizon.hollowengine.common.vfx.modules

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForCompoundNBT

/**
 * A VFX emitter module whose type is not registered in this game, such as when the addon providing it is missing.
 *
 * Keeps its raw stored payload untouched and writes it back unchanged so saving a scene or `.vfx` without that addon
 * does not lose the module or its parent emitter.
 */
class UnknownVfxModuleSpec(
    val typeId: String,
    val payload: CompoundTag,
) : VfxModuleSpec() {
    override val id: String
        get() = payload.getString(ID_KEY).ifBlank { typeId }

    override val enabled: Boolean
        get() = if (payload.contains(ENABLED_KEY, Tag.TAG_ANY_NUMERIC.toInt())) payload.getBoolean(ENABLED_KEY) else true

    override fun withEnabled(enabled: Boolean): VfxModuleSpec =
        UnknownVfxModuleSpec(typeId, payload.copy().apply { putBoolean(ENABLED_KEY, enabled) })

    fun serializer(): KSerializer<VfxModuleSpec> = Serializer(typeId)

    override fun equals(other: Any?): Boolean =
        this === other || (other is UnknownVfxModuleSpec && typeId == other.typeId && payload == other.payload)

    override fun hashCode(): Int = 31 * typeId.hashCode() + payload.hashCode()

    override fun toString(): String = "UnknownVfxModuleSpec($typeId, id=$id)"

    private class Serializer(private val typeId: String) : KSerializer<VfxModuleSpec> {
        @OptIn(ExperimentalSerializationApi::class)
        override val descriptor: SerialDescriptor = SerialDescriptor(typeId, ForCompoundNBT.descriptor)

        override fun serialize(encoder: Encoder, value: VfxModuleSpec) =
            ForCompoundNBT.serializePolymorphicPayload(encoder, typeId, (value as UnknownVfxModuleSpec).payload)

        override fun deserialize(decoder: Decoder): UnknownVfxModuleSpec =
            UnknownVfxModuleSpec(typeId, ForCompoundNBT.deserializePolymorphicPayload(decoder))
    }

    companion object {
        private const val ID_KEY = "id"
        private const val ENABLED_KEY = "enabled"

        fun deserializerFor(typeId: String): DeserializationStrategy<VfxModuleSpec> = Serializer(typeId)
    }
}
