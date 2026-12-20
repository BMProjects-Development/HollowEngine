package ru.hollowhorizon.hollowengine.common.animation

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.api.schema.SchemaField
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForTag
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import java.util.UUID

/** Read keys without resolving the scene or loading addon classes. */
internal object PropertyTrackSerializer : KSerializer<PropertyAnimationTrack> {
    @Serializable
    private data class Key(val time: Float, @Serializable(ForTag::class) val value: Tag)

    @Serializable
    private data class Track(
        val target: SceneAddress? = null,
        val componentId: @Serializable(ForUuid::class) UUID? = null,
        val property: String,
        val curves: List<TrackCurve> = emptyList(),
        val discrete: List<Key> = emptyList(),
        val discreteVisible: Boolean = true,
        val valueType: String = "",
        val editing: TrackEditing = TrackEditing(),
    )

    override val descriptor = Track.serializer().descriptor

    override fun serialize(encoder: Encoder, value: PropertyAnimationTrack) {
        val keys = value.discrete.map { Key(it.time, it.value.payload) }
        val track = Track(value.target, value.componentId, value.property, value.curves, keys, value.discreteVisible,
            value.valueType, value.editing)
        encoder.encodeSerializableValue(Track.serializer(), track)
    }

    override fun deserialize(decoder: Decoder): PropertyAnimationTrack {
        val track = decoder.decodeSerializableValue(Track.serializer())
        val keys = track.discrete.map {
            val value = if (track.valueType.isEmpty()) legacy(it.value) else DiscreteValue(track.valueType, it.value)
            DiscreteKey(it.time, value)
        }
        return PropertyAnimationTrack(
            track.target, track.componentId, track.property, track.curves, keys, track.discreteVisible,
            keys.firstOrNull()?.value?.typeId ?: track.valueType, track.editing,
        )
    }

    /** Early discrete keys used a polymorphic wrapper per key, including for asset paths stored as strings. */
    private fun legacy(tag: Tag): DiscreteValue {
        val wrapper = tag as CompoundTag
        val kind = wrapper.allKeys.single()
        val data = wrapper.getCompound(kind)
        return when (kind) {
            "text" -> DiscreteValue("hollowengine:string", checkNotNull(data["text"]))
            "resource", "enum" -> DiscreteValue("", tag)
            "texture" -> DiscreteValue("hollowengine:texture", checkNotNull(data["source"]))
            else -> DiscreteValue(kind, data)
        }
    }
}

/** Legacy asset paths and enum constants can only be migrated after the target field is known. */
internal fun DiscreteValue.boundTo(type: DiscreteType<*>, field: SchemaField?, current: Any): DiscreteValue? {
    if (typeId.isNotEmpty()) return takeIf { typeId == type.id }
    val wrapper = payload as? CompoundTag ?: return null
    if (wrapper.contains("resource") && (current is String || current is ResourceLocation)) {
        return DiscreteValue(type.id, wrapper.getCompound("resource")["location"] ?: return null)
    }
    if (wrapper.contains("enum") && current is Enum<*>) {
        val name = wrapper.getCompound("enum").getString("name")
        val item = current.declaringJavaClass.enumConstants.firstOrNull { it.name == name } ?: return null
        return type.encode(item, field)
    }
    return null
}
