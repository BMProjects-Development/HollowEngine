package ru.hollowhorizon.hollowengine.client.ui

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.schema.SchemaCopyable
import ru.hollowhorizon.hollowengine.client.ui.UiLength.*
import ru.hollowhorizon.hollowengine.common.utils.Color

@Serializable
enum class UiAlign {
    AUTO,
    START,
    CENTER,
    END,
    STRETCH,
    SPACE_BETWEEN,
    SPACE_AROUND,
    SPACE_EVENLY,

    JUSTIFY
}

@Serializable
sealed interface UiLength : SchemaCopyable {
    /** Content-sized, but may shrink to the available space and stretch under `align: stretch`. */
    @Serializable
    @SerialName("auto")
    data object Auto : UiLength {
        override fun copyForSchema() = this
    }

    /**
     * Fit-content: the box is exactly as large as its children/content and never shrinks to the
     * available space nor stretches. This is the default for `width`/`height`, so a `Row` of text
     * keeps its natural size instead of being squeezed. Use [Auto]/[Fill]/percent for flexible boxes.
     */
    @Serializable
    @SerialName("fit")
    data object Fit : UiLength {
        override fun copyForSchema() = this
    }

    @Serializable
    @SerialName("fill")
    data object Fill : UiLength {
        override fun copyForSchema() = this
    }

    @Serializable
    @SerialName("px")
    @SchemaType
    data class Px(val value: Float) : UiLength

    @Serializable
    @SerialName("percent")
    @SchemaType
    data class Percent(val value: Float) : UiLength

    @Serializable
    @SerialName("add")
    @SchemaType
    data class Addition(val first: UiLength = Px(0f), val second: UiLength = Px(0f)) : UiLength

    @Serializable
    @SerialName("subtract")
    @SchemaType
    data class Substraction(val first: UiLength = Px(0f), val second: UiLength = Px(0f)) : UiLength

    fun resolve(reference: Float, autoValue: Float = 0f): Float = when (this) {
        Auto, Fit -> autoValue
        Fill -> reference
        is Px -> value
        is Percent -> reference * value
        is Addition -> first.resolve(reference, autoValue) + second.resolve(reference, autoValue)
        is Substraction -> first.resolve(reference, autoValue) - second.resolve(reference, autoValue)
    }
}

@Serializable
@SchemaType
data class UiSize(
    val width: UiLength = Auto,
    val height: UiLength = Auto,
)

@Serializable
@SchemaType
data class UiInsets(
    val left: UiLength = 0.px,
    val top: UiLength = 0.px,
    val right: UiLength = 0.px,
    val bottom: UiLength = 0.px,
) {
    companion object {
        val Zero = UiInsets()

        fun all(value: UiLength) = UiInsets(value, value, value, value)

        fun hv(horizontal: UiLength, vertical: UiLength) = UiInsets(horizontal, vertical, horizontal, vertical)
    }
}

@Serializable
@SchemaType
data class UiVec3(
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
) {
    companion object {
        val Zero = UiVec3()
        val One = UiVec3(1f, 1f, 1f)
    }
}

@Serializable
@SchemaType
data class UiPosition(
    val x: UiLength = 0.px,
    val y: UiLength = 0.px,
    val z: Float = 0f,
) {
    fun resolve(parentWidth: Float, parentHeight: Float): UiVec3 = UiVec3(
        x = x.resolve(parentWidth),
        y = y.resolve(parentHeight),
        z = z,
    )
}

@Serializable
@SchemaType
data class UiTransformPivot(
    val x: UiLength = 50.percent,
    val y: UiLength = 50.percent,
    val z: UiLength = 0.px,
) {
    fun resolve(width: Float, height: Float, depth: Float = 0f): UiVec3 = UiVec3(
        x = x.resolve(width),
        y = y.resolve(height),
        z = z.resolve(depth),
    )

    companion object {
        val Center = UiTransformPivot()
        val TopLeft = UiTransformPivot(0.px, 0.px, 0.px)
        val TopCenter = UiTransformPivot(50.percent, 0.px, 0.px)
        val TopRight = UiTransformPivot(100.percent, 0.px, 0.px)
        val CenterLeft = UiTransformPivot(0.px, 50.percent, 0.px)
        val CenterRight = UiTransformPivot(100.percent, 50.percent, 0.px)
        val BottomLeft = UiTransformPivot(0.px, 100.percent, 0.px)
        val BottomCenter = UiTransformPivot(50.percent, 100.percent, 0.px)
        val BottomRight = UiTransformPivot(100.percent, 100.percent, 0.px)
    }
}

// TODO: Replace with Color from common.utils
internal fun Color.toUi(): UiColor = UiColor(r, g, b, a)
internal fun UiColor.toColor(): Color = Color(red, green, blue, alpha)

@Serializable
@SchemaType
data class UiColor(
    val red: Float,
    val green: Float,
    val blue: Float,
    val alpha: Float = 1f,
) {
    /**
     * Mixes in premultiplied alpha, as CSS does. A straight mix from `transparent`, which is black at
     * zero alpha, would pass through a dark translucent gray and flash darker before fading in.
     */
    fun interpolate(to: UiColor, progress: Float): UiColor {
        val mixedAlpha = alpha + (to.alpha - alpha) * progress
        if (mixedAlpha <= MinPremultipliedAlpha) {
            return UiColor(
                red = red + (to.red - red) * progress,
                green = green + (to.green - green) * progress,
                blue = blue + (to.blue - blue) * progress,
                alpha = mixedAlpha,
            )
        }
        fun channel(from: Float, target: Float) =
            (from * alpha + (target * to.alpha - from * alpha) * progress) / mixedAlpha
        return UiColor(channel(red, to.red), channel(green, to.green), channel(blue, to.blue), mixedAlpha)
    }

    fun over(base: UiColor): UiColor {
        val mixedAlpha = alpha + base.alpha * (1f - alpha)
        if (mixedAlpha <= MinPremultipliedAlpha) return Transparent
        fun channel(top: Float, bottom: Float) = (top * alpha + bottom * base.alpha * (1f - alpha)) / mixedAlpha
        return UiColor(channel(red, base.red), channel(green, base.green), channel(blue, base.blue), mixedAlpha)
    }

    fun toArgb(): Int {
        fun channel(value: Float) = (value.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        return (channel(alpha) shl 24) or (channel(red) shl 16) or (channel(green) shl 8) or channel(blue)
    }

    companion object {
        val Transparent = UiColor(0f, 0f, 0f, 0f)
        val White = UiColor(1f, 1f, 1f, 1f)
        val Black = UiColor(0f, 0f, 0f, 1f)

        /** Below this the mix has no color worth recovering, and dividing by it would blow up. */
        private const val MinPremultipliedAlpha = 1e-4f

        fun fromArgb(argb: Int) = UiColor(
            red = (argb ushr 16 and 0xFF) / 255f,
            green = (argb ushr 8 and 0xFF) / 255f,
            blue = (argb and 0xFF) / 255f,
            alpha = (argb ushr 24 and 0xFF) / 255f,
        )
    }
}

/**
 * Dashes along a border, measured along its center line.
 */
@Serializable
@SchemaType
data class UiBorderDash(val length: Float, val gap: Float) {
    val isSolid: Boolean get() = length <= 0f || gap <= 0f
}
