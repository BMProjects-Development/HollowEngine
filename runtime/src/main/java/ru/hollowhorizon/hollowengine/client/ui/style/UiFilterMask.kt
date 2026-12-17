package ru.hollowhorizon.hollowengine.client.ui.style

import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.schema.SchemaCopyable
import ru.hollowhorizon.hollowengine.common.ui.scene.TextureSource

@Serializable
enum class MaskChannel { ALPHA, RED, GREEN, BLUE, LUMINANCE }

/** The weight of one filter, evaluated in the unpadded widget's UV space. */
@Serializable
@SchemaType
data class UiFilterMask(
    val input: Input = Input.SourceAlpha,
    val inverted: Boolean = false,
    val low: Float = 0f,
    val high: Float = 1f,
) {
    init {
        require(low in 0f..1f && high in low..1f)
    }

    @Serializable
    sealed interface Input : SchemaCopyable {
        @Serializable
        data object SourceAlpha : Input {
            override fun copyForSchema() = this
        }

        @Serializable
        @SchemaType
        data class Image(val source: TextureSource, val channel: MaskChannel = MaskChannel.ALPHA) : Input

        @Serializable
        @SchemaType
        data class Gradient(val profile: UiFilterEffect.LinearMask, val radial: Boolean = false) : Input
    }

    internal val provider get() = (input as? Input.Image)?.source as? TextureSource.Output

    internal fun interpolate(to: UiFilterMask, t: Float): UiFilterMask {
        if (t >= 1f) return to
        val other = to.input
        val next = if (input is Input.Gradient && other is Input.Gradient && input.radial == other.radial) {
            input.copy(profile = input.profile.interpolate(other.profile, t) as UiFilterEffect.LinearMask)
        } else input
        return copy(input = next, low = low + (to.low - low) * t, high = high + (to.high - high) * t)
    }
}
