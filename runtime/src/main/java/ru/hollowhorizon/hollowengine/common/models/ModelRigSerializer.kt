package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import ru.hollowhorizon.hollowengine.common.scene.migration.LegacyNodePlacement
import ru.hollowhorizon.hollowengine.common.scene.migration.migrateLegacyPlacements
import ru.hollowhorizon.hollowengine.common.utils.nbt.ICanDecodeCompoundNBT
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat

/** The old placement fields are read from file data once and stored as ordinary rig bones. */
@OptIn(ExperimentalSerializationApi::class)
internal object ModelRigSerializer : KSerializer<ModelRig> {
    private val delegate = ModelRig.generatedSerializer()
    override val descriptor get() = delegate.descriptor

    override fun serialize(encoder: Encoder, value: ModelRig) = delegate.serialize(encoder, value)

    override fun deserialize(decoder: Decoder): ModelRig = when (decoder) {
        is ICanDecodeCompoundNBT -> {
            val tag = decoder.decodeCompoundNBT()
            val rig = NBTFormat.deserialize(delegate, tag)
            if (tag.contains("formatVersion")) rig else rig.migrateLegacyPlacements { parent, index ->
                val owner = if (parent == null) tag else tag.getCompound("bones").getCompound(parent)
                val entry = owner.getList("attachments", Tag.TAG_COMPOUND.toInt()).getCompound(index)
                val data = entry.allKeys.singleOrNull()?.let(entry::get) as? CompoundTag
                data?.let { NBTFormat.deserialize(LegacyNodePlacement.serializer(), it) } ?: LegacyNodePlacement()
            }
        }
        is JsonDecoder -> {
            val data = decoder.decodeJsonElement()
            val rig = decoder.json.decodeFromJsonElement(delegate, data)
            if (data !is JsonObject || "formatVersion" in data) rig else rig.migrateLegacyPlacements { parent, index ->
                val holder = if (parent == null) data else (data["bones"] as? JsonObject)?.get(parent) as? JsonObject
                val spec = (holder?.get("attachments") as? JsonArray)?.getOrNull(index)
                if (spec == null) LegacyNodePlacement()
                else decoder.json.decodeFromJsonElement(LegacyNodePlacement.serializer(), spec)
            }
        }
        else -> delegate.deserialize(decoder)
    }
}
