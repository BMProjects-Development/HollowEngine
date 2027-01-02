package ru.hollowhorizon.hollowengine.common.sounds

import ru.hollowhorizon.hollowengine.api.schema.SchemaCopyable
import ru.hollowhorizon.hollowengine.api.SchemaType
import kotlinx.serialization.*
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.modules.PolymorphicModuleBuilder
import kotlinx.serialization.modules.SerializersModuleBuilder
import kotlinx.serialization.modules.polymorphic
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionPoints
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorDescription
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorRange
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForCompoundNBT
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.utils.nbt.TagModuleRevision
import kotlin.reflect.KClass
import ru.hollowhorizon.hollowengine.generated.Lang


/**
 * Something a sound passes through on its way to the listener: a filter that takes away frequencies, or an
 * effect, as an echo, mixed in with it. The server names them, so each kind is registered with [SoundFilterTypes];
 * the client decides how it sounds.
 */
@Serializable
abstract class SoundFilter : SchemaCopyable

/** One kind of [SoundFilter]: how it is stored, and what the editor calls it. */
class SoundFilterType<S : SoundFilter>(
    val id: String,
    val specClass: KClass<S>,
    val serializer: KSerializer<S>,
) {
    val key: ResourceLocation = id.rl
}

/** The kinds of filter a sound may have; addons add their own. */
object SoundFilterTypes {
    val point = ExtensionPoints.create<SoundFilterType<*>>("hollowengine:sound/filter_types".rl)

    init {
        point.onChange(TagModuleRevision::invalidate)
        register(SoundFilterType(LowPassFilter.TYPE_ID, LowPassFilter::class, LowPassFilter.serializer()))
        register(SoundFilterType(HighPassFilter.TYPE_ID, HighPassFilter::class, HighPassFilter.serializer()))
        register(SoundFilterType(BandPassFilter.TYPE_ID, BandPassFilter::class, BandPassFilter.serializer()))
        register(SoundFilterType(ReverbFilter.TYPE_ID, ReverbFilter::class, ReverbFilter.serializer()))
        register(SoundFilterType(EchoFilter.TYPE_ID, EchoFilter::class, EchoFilter.serializer()))
        register(SoundFilterType(DistortionFilter.TYPE_ID, DistortionFilter::class, DistortionFilter.serializer()))
    }

    fun register(type: SoundFilterType<*>): ExtensionHandle = point.register(type.key, type)

    val all: List<SoundFilterType<*>> get() = point.extensions

    fun registerInto(builder: SerializersModuleBuilder) {
        builder.polymorphic(SoundFilter::class) {
            all.forEach { type -> subclass(type) }
            defaultDeserializer { typeId -> typeId?.let(UnknownSoundFilter::deserializerFor) }
        }
        builder.polymorphicDefaultSerializer(SoundFilter::class) { spec ->
            (spec as? UnknownSoundFilter)?.serializer()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun PolymorphicModuleBuilder<SoundFilter>.subclass(type: SoundFilterType<*>) =
        subclass(type.specClass as KClass<SoundFilter>, type.serializer as KSerializer<SoundFilter>)
}

/**
 * A sound filter whose type is not registered in this game, such as when the addon providing it is missing.
 *
 * Preserves its stored payload untouched so saving a scene or asset without that addon does not lose the filter
 * or its parent sound component.
 */
class UnknownSoundFilter(
    val typeId: String,
    val payload: CompoundTag,
) : SoundFilter() {
    override fun copyForSchema() = UnknownSoundFilter(typeId, payload.copy())

    fun serializer(): KSerializer<SoundFilter> = Serializer(typeId)

    override fun equals(other: Any?): Boolean =
        this === other || (other is UnknownSoundFilter && typeId == other.typeId && payload == other.payload)

    override fun hashCode(): Int = 31 * typeId.hashCode() + payload.hashCode()

    override fun toString(): String = "UnknownSoundFilterSpec($typeId)"

    private class Serializer(private val typeId: String) : KSerializer<SoundFilter> {
        @OptIn(ExperimentalSerializationApi::class)
        override val descriptor: SerialDescriptor = SerialDescriptor(typeId, ForCompoundNBT.descriptor)

        override fun serialize(encoder: Encoder, value: SoundFilter) =
            ForCompoundNBT.serializePolymorphicPayload(encoder, typeId, (value as UnknownSoundFilter).payload)

        override fun deserialize(decoder: Decoder): UnknownSoundFilter =
            UnknownSoundFilter(typeId, ForCompoundNBT.deserializePolymorphicPayload(decoder))
    }

    companion object {
        fun deserializerFor(typeId: String): DeserializationStrategy<SoundFilter> = Serializer(typeId)
    }
}

/** Takes away what is above [cutoff], as a wall or water does. */
@Serializable
@SerialName(LowPassFilter.TYPE_ID)
@EditorName(Lang.Hollowengine.Gui.SoundFilter.LOW_PASS)
@SchemaType
data class LowPassFilter(
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.CUTOFF) @EditorDescription(Lang.Hollowengine.Gui.SoundFilter.Cutoff.HINT) @EditorRange(
        min = 20.0,
        max = 20000.0
    ) val cutoff: Float = 1000f,
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.GAIN) @EditorRange(min = 0.0, max = 1.0, slider = true) val gain: Float = 1f,
) : SoundFilter() {
    companion object {
        const val TYPE_ID = "hollowengine:sound/low_pass"
    }
}

/** Takes away what is below [cutoff], as a small speaker does. */
@Serializable
@SerialName(HighPassFilter.TYPE_ID)
@EditorName(Lang.Hollowengine.Gui.SoundFilter.HIGH_PASS)
@SchemaType
data class HighPassFilter(
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.CUTOFF) @EditorDescription(Lang.Hollowengine.Gui.SoundFilter.Cutoff.HINT) @EditorRange(
        min = 20.0,
        max = 20000.0
    ) val cutoff: Float = 1000f,
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.GAIN) @EditorRange(min = 0.0, max = 1.0, slider = true) val gain: Float = 1f,
) : SoundFilter() {
    companion object {
        const val TYPE_ID = "hollowengine:sound/high_pass"
    }
}

/** Keeps what lies between [low] and [high], as a radio or a telephone does. */
@Serializable
@SerialName(BandPassFilter.TYPE_ID)
@EditorName(Lang.Hollowengine.Gui.SoundFilter.BAND_PASS)
@SchemaType
data class BandPassFilter(
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.LOW) @EditorRange(min = 20.0, max = 20000.0) val low: Float = 300f,
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.HIGH) @EditorRange(min = 20.0, max = 20000.0) val high: Float = 3000f,
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.GAIN) @EditorRange(min = 0.0, max = 1.0, slider = true) val gain: Float = 1f,
) : SoundFilter() {
    companion object {
        const val TYPE_ID = "hollowengine:sound/band_pass"
    }
}

/** The sound of a room, a cave or a hall: what comes back from the walls. */
@Serializable
@SerialName(ReverbFilter.TYPE_ID)
@EditorName(Lang.Hollowengine.Gui.SoundFilter.REVERB)
@SchemaType
data class ReverbFilter(
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.DECAY) @EditorDescription(Lang.Hollowengine.Gui.SoundFilter.Decay.HINT) @EditorRange(
        min = 0.1,
        max = 20.0
    ) val decay: Float = 1.5f,
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.DENSITY) @EditorDescription(Lang.Hollowengine.Gui.SoundFilter.Density.HINT) @EditorRange(
        min = 0.0,
        max = 1.0,
        slider = true
    ) val density: Float = 1f,
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.DIFFUSION) @EditorDescription(Lang.Hollowengine.Gui.SoundFilter.Diffusion.HINT) @EditorRange(
        min = 0.0,
        max = 1.0,
        slider = true
    ) val diffusion: Float = 1f,
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.DAMPING) @EditorDescription(Lang.Hollowengine.Gui.SoundFilter.Damping.HINT) @EditorRange(
        min = 0.0,
        max = 1.0,
        slider = true
    ) val damping: Float = 0.1f,
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.REFLECTIONS) @EditorRange(min = 0.0, max = 3.16) val reflections: Float = 0.05f,
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.REFLECTIONS_DELAY) @EditorRange(min = 0.0, max = 0.3) val reflectionsDelay: Float = 0.007f,
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.LATE) @EditorRange(min = 0.0, max = 10.0) val late: Float = 1.26f,
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.WET) @EditorDescription(Lang.Hollowengine.Gui.SoundFilter.Wet.HINT) @EditorRange(
        min = 0.0,
        max = 1.0,
        slider = true
    ) val wet: Float = 0.5f,
) : SoundFilter() {
    companion object {
        const val TYPE_ID = "hollowengine:sound/reverb"
    }
}

/** Repeats of the sound that come back and die away: a delay. */
@Serializable
@SerialName(EchoFilter.TYPE_ID)
@EditorName(Lang.Hollowengine.Gui.SoundFilter.ECHO)
@SchemaType
data class EchoFilter(
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.DELAY) @EditorDescription(Lang.Hollowengine.Gui.SoundFilter.Delay.HINT) @EditorRange(
        min = 0.0,
        max = 0.207
    ) val delay: Float = 0.1f,
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.STEREO_DELAY) @EditorRange(min = 0.0, max = 0.404) val stereoDelay: Float = 0.1f,
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.FEEDBACK) @EditorDescription(Lang.Hollowengine.Gui.SoundFilter.Feedback.HINT) @EditorRange(
        min = 0.0,
        max = 1.0,
        slider = true
    ) val feedback: Float = 0.5f,
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.DAMPING) @EditorRange(min = 0.0, max = 0.99, slider = true) val damping: Float = 0.5f,
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.SPREAD) @EditorRange(min = -1.0, max = 1.0, slider = true) val spread: Float = -1f,
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.WET) @EditorDescription(Lang.Hollowengine.Gui.SoundFilter.Wet.HINT) @EditorRange(
        min = 0.0,
        max = 1.0,
        slider = true
    ) val wet: Float = 0.5f,
) : SoundFilter() {
    companion object {
        const val TYPE_ID = "hollowengine:sound/echo"
    }
}

/** Overdrives the sound until it breaks up, as a broken speaker or a radio does. */
@Serializable
@SerialName(DistortionFilter.TYPE_ID)
@EditorName(Lang.Hollowengine.Gui.SoundFilter.DISTORTION)
@SchemaType
data class DistortionFilter(
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.EDGE)
    @EditorDescription(Lang.Hollowengine.Gui.SoundFilter.Edge.HINT)
    @EditorRange(min = 0.0, max = 1.0, slider = true)
    val edge: Float = 0.2f,
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.GAIN)
    @EditorRange(min = 0.01, max = 1.0, slider = true)
    val gain: Float = 0.05f,
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.TONE)
    @EditorDescription(Lang.Hollowengine.Gui.SoundFilter.Tone.HINT)
    @EditorRange(min = 80.0, max = 24000.0)
    val tone: Float = 8000f,
    @EditorName(Lang.Hollowengine.Gui.SoundFilter.MIX)
    @EditorDescription(Lang.Hollowengine.Gui.SoundFilter.Mix.HINT)
    @EditorRange(min = 0.0, max = 1.0, slider = true)
    val mix: Float = 1f,
) : SoundFilter() {
    companion object {
        const val TYPE_ID = "hollowengine:sound/distortion"
    }
}
