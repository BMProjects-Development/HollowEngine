package ru.hollowhorizon.hollowengine.common.animation

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.KSerializer
import net.minecraft.nbt.Tag
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat

data class DiscreteKey(val time: Float, val value: DiscreteValue)

/** Opaque snapshots survive an unavailable addon. The file stores the type once on the track. */
@ConsistentCopyVisibility
data class DiscreteValue internal constructor(val typeId: String, internal val payload: Tag) {
    fun accepts(other: DiscreteValue) = typeId == other.typeId

    internal fun <T> decode(serializer: DeserializationStrategy<T>): T? =
        runCatching { NBTFormat.deserialize(serializer, payload) }.getOrNull()

    fun remap(move: (SceneAddress) -> SceneAddress): DiscreteValue =
        (AnimationValueTypes.byId(typeId) as? DiscreteType<*>)?.remap(this, move) ?: this
}

/** Each player owns its decoded values. No shared asset holds a serializer from an unloaded addon. */
internal class DiscreteSample {
    private var key: DiscreteValue? = null
    private var codec: KSerializer<*>? = null
    private var decoded: Any? = null

    fun read(value: DiscreteValue, serializer: KSerializer<Any>): Any? {
        if (value !== key || serializer !== codec) {
            key = value
            codec = serializer
            decoded = value.decode(serializer)
        }
        return decoded
    }
}

/** Only siblings in one NLA row compete by weight. Other rows and layers keep evaluation order. */
internal class ClipContribution(val row: Any, val start: Float, val order: Int)

internal fun AnimationMoment.supersedes(previous: AnimationMoment): Boolean {
    for (i in 0 until minOf(contributions.size, previous.contributions.size)) {
        val current = contributions[i]
        val other = previous.contributions[i]
        if (current === other) continue
        if (current.row !== other.row) return true
        if (weight != previous.weight) return weight > previous.weight
        if (current.start != other.start) return current.start > other.start
        return current.order >= other.order
    }
    return true
}
