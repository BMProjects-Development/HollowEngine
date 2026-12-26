package ru.hollowhorizon.hollowengine.common.utils

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorWidget
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorWidgets
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec4f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec4f
import ru.hollowhorizon.hollowengine.common.utils.math.clamp
import ru.hollowhorizon.hollowengine.common.utils.math.toDeg
import ru.hollowhorizon.hollowengine.common.utils.math.toRad
import kotlin.math.*

/** Straight RGBA components. Use [snapshot] before retaining a reusable [MutableColor]. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@EditorWidget(EditorWidgets.COLOR)
open class Color(
    @JsonNames("red") open val r: Float = 1f,
    @JsonNames("green") open val g: Float = 1f,
    @JsonNames("blue") open val b: Float = 1f,
    @JsonNames("alpha") open val a: Float = 1f,
) {

    val rgb: Vec3f
        get() = Vec3f(r, g, b)

    constructor(other: Color) : this(other.r, other.g, other.b, other.a)
    constructor(rgb: Vec3f, a: Float) : this(rgb.x, rgb.y, rgb.z, a)

    fun copy(r: Float = this.r, g: Float = this.g, b: Float = this.b, a: Float = this.a): Color = Color(r, g, b, a)

    internal val isImmutable: Boolean get() = javaClass == Color::class.java

    /** Keeps mutable channel values from changing after publication. */
    fun snapshot(): Color = if (isImmutable) this else copy()

    fun mulAlpha(factor: Float): Color = if (factor == 1f) snapshot() else copy(a = a * factor)

    fun tintedBy(tint: Color): Color =
        if (tint == WHITE) snapshot() else Color(r * tint.r, g * tint.g, b * tint.b, a * tint.a)

    /** Interpolates in premultiplied alpha so fading from transparent keeps the target hue. */
    fun interpolate(to: Color, progress: Float): Color {
        val alpha = a + (to.a - a) * progress
        if (alpha <= MIN_PREMULTIPLIED_ALPHA) {
            return Color(r + (to.r - r) * progress, g + (to.g - g) * progress, b + (to.b - b) * progress, alpha)
        }
        fun channel(from: Float, target: Float) = (from * a + (target * to.a - from * a) * progress) / alpha
        return Color(channel(r, to.r), channel(g, to.g), channel(b, to.b), alpha)
    }

    /** Composites this foreground over [base] and returns straight RGBA. */
    fun over(base: Color): Color {
        val remaining = base.a * (1f - a)
        val alpha = a + remaining
        if (alpha <= MIN_PREMULTIPLIED_ALPHA) return TRANSPARENT
        fun channel(top: Float, bottom: Float) = (top * a + bottom * remaining) / alpha
        return Color(channel(r, base.r), channel(g, base.g), channel(b, base.b), alpha)
    }

    fun toArgb(): Int {
        fun channel(value: Float) = (value.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        return (channel(a) shl 24) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
    }

    /**
     * Linearly interpolates this and another color and returns the result as an (optionally provided)
     * [MutableColor]: `result = that * weight + this * (1 - weight)`. Alias for [mix].
     * @see mix
     */
    fun lerp(that: Color, weight: Float, result: MutableColor = MutableColor()) = mix(that, weight, result)

    /**
     * Linearly interpolates this and another color and returns the result as an (optionally provided)
     * [MutableColor]: `result = that * weight + this * (1 - weight)`.
     * @see lerp
     */
    fun mix(that: Color, weight: Float, result: MutableColor = MutableColor()): MutableColor {
        result.r = r + (that.r - r) * weight
        result.g = g + (that.g - g) * weight
        result.b = b + (that.b - b) * weight
        result.a = a + (that.a - a) * weight
        return result
    }

    /**
     * Returns a new color with this color's rgb channels scaled by the given factor and an unchanged alpha value.
     */
    fun mulRgb(factor: Float, result: MutableColor = MutableColor()): MutableColor {
        return result.set(this).mulRgb(factor)
    }

    /**
     * Returns a new color with this color's rgb channels and the given alpha value.
     */
    fun withAlpha(alpha: Float, result: MutableColor = MutableColor()): MutableColor {
        return result.set(r, g, b, alpha)
    }

    /**
     * Converts this color to linear space, assuming that it is in sRGB space. Same as calling [applyGamma] with
     * [GAMMA_sRGB_TO_LINEAR].
     */
    fun toLinear(result: MutableColor = MutableColor()): MutableColor = applyGamma(GAMMA_sRGB_TO_LINEAR, result)

    /**
     * Converts this color to sRGB space, assuming that it is in linear space. Same as calling [applyGamma] with
     * [GAMMA_LINEAR_TO_sRGB].
     */
    fun toSrgb(result: MutableColor = MutableColor()): MutableColor = applyGamma(GAMMA_LINEAR_TO_sRGB, result)

    /**
     * Applies the given gamma value to this color and returns the result as an (optionally provided) [MutableColor].
     * @see toLinear
     * @see toSrgb
     */
    fun applyGamma(gamma: Float, result: MutableColor = MutableColor()): MutableColor {
        return result.set(r.pow(gamma), g.pow(gamma), b.pow(gamma), a)
    }

    /** Converts sRGB to HSV, treating chroma below [minChroma] as gray. */
    @JvmOverloads
    fun toHsv(minChroma: Float = 0.001f): Hsv {
        val red = r.clamp()
        val green = g.clamp()
        val blue = b.clamp()
        val value = maxOf(red, green, blue)
        val delta = value - minOf(red, green, blue)
        if (delta == 0f || delta < minChroma) return Hsv(0f, 0f, value)
        val hue = when (value) {
            red -> ((green - blue) / delta).mod(6f)
            green -> (blue - red) / delta + 2f
            else -> (red - green) / delta + 4f
        }
        return Hsv(hue * 60f, delta / value, value)
    }

    /**
     * Translates this color from linear rgb into Oklab color space.
     */
    fun toOklab(): Oklab {
        val l = (0.4122215f * r + 0.5363326f * g + 0.0514460f * b).pow(1/3f)
        val m = (0.2119035f * r + 0.6806995f * g + 0.1073970f * b).pow(1/3f)
        val s = (0.0883025f * r + 0.2817189f * g + 0.6299787f * b).pow(1/3f)

        return Oklab(
            l = 0.2104543f * l + 0.7936178f * m - 0.0040720f * s,
            a = 1.9779985f * l - 2.4285922f * m + 0.4505937f * s,
            b = 0.0259040f * l + 0.7827718f * m - 0.8086758f * s
        )
    }

    /**
     * Returns this color encoded in a hex string of the format "rrggbbaa" (if inclAlpha is true - the default) or
     * "rrggbb" (if inclAlpha is false).
     */
    fun toHexString(inclAlpha: Boolean = true): String {
        val argb = toArgb()
        val packed = if (inclAlpha) argb.rotateLeft(8) else argb and 0xFFFFFF
        return packed.toUInt().toString(16).padStart(if (inclAlpha) 8 else 6, '0')
    }

    fun toVec4f(): Vec4f = Vec4f(r, g, b, a)

    fun toMutableVec4f(result: MutableVec4f = MutableVec4f()): MutableVec4f = result.set(r, g, b, a)

    override fun toString(): String = "($r, $g, $b, $a)"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Color) return false
        return r == other.r && g == other.g && b == other.b && a == other.a
    }

    override fun hashCode(): Int {
        fun channel(value: Float) = if (value == 0f) 0 else value.hashCode()
        var result = channel(r)
        result = 31 * result + channel(g)
        result = 31 * result + channel(b)
        return 31 * result + channel(a)
    }

    companion object {
        private const val MIN_PREMULTIPLIED_ALPHA = 1e-4f
        const val GAMMA_sRGB_TO_LINEAR = 2.2f
        const val GAMMA_LINEAR_TO_sRGB = 1f / 2.2f

        val TRANSPARENT = Color(0f, 0f, 0f, 0f)
        val ZERO = TRANSPARENT
        val BLACK = Color(0.0f, 0.0f, 0.0f, 1.0f)
        val DARK_GRAY = Color(0.25f, 0.25f, 0.25f, 1.0f)
        val GRAY = Color(0.5f, 0.5f, 0.5f, 1.0f)
        val LIGHT_GRAY = Color(0.75f, 0.75f, 0.75f, 1.0f)
        val WHITE = Color(1.0f, 1.0f, 1.0f, 1.0f)

        val RED = Color(1.0f, 0.0f, 0.0f, 1.0f)
        val GREEN = Color(0.0f, 1.0f, 0.0f, 1.0f)
        val BLUE = Color(0.0f, 0.0f, 1.0f, 1.0f)
        val YELLOW = Color(1.0f, 1.0f, 0.0f, 1.0f)
        val CYAN = Color(0.0f, 1.0f, 1.0f, 1.0f)
        val MAGENTA = Color(1.0f, 0.0f, 1.0f, 1.0f)
        val ORANGE = Color(1.0f, 0.5f, 0.0f, 1.0f)
        val LIME = Color(0.7f, 1.0f, 0.0f, 1.0f)

        val LIGHT_RED = Color(1.0f, 0.5f, 0.5f, 1.0f)
        val LIGHT_GREEN = Color(0.5f, 1.0f, 0.5f, 1.0f)
        val LIGHT_BLUE = Color(0.5f, 0.5f, 1.0f, 1.0f)
        val LIGHT_YELLOW = Color(1.0f, 1.0f, 0.5f, 1.0f)
        val LIGHT_CYAN = Color(0.5f, 1.0f, 1.0f, 1.0f)
        val LIGHT_MAGENTA = Color(1.0f, 0.5f, 1.0f, 1.0f)
        val LIGHT_ORANGE = Color(1.0f, 0.75f, 0.5f, 1.0f)

        val DARK_RED = Color(0.5f, 0.0f, 0.0f, 1.0f)
        val DARK_GREEN = Color(0.0f, 0.5f, 0.0f, 1.0f)
        val DARK_BLUE = Color(0.0f, 0.0f, 0.5f, 1.0f)
        val DARK_YELLOW = Color(0.5f, 0.5f, 0.0f, 1.0f)
        val DARK_CYAN = Color(0.0f, 0.5f, 0.5f, 1.0f)
        val DARK_MAGENTA = Color(0.5f, 0.0f, 0.5f, 1.0f)
        val DARK_ORANGE = Color(0.5f, 0.25f, 0.0f, 1.0f)

        fun fromArgb(argb: Int): Color = Color(
            r = (argb ushr 16 and 0xFF) / 255f,
            g = (argb ushr 8 and 0xFF) / 255f,
            b = (argb and 0xFF) / 255f,
            a = (argb ushr 24) / 255f,
        )

        /** Reads up to eight RGBA digits, optionally prefixed with '#'. Short forms repeat each digit. */
        fun fromHex(hex: String): Color {
            if (hex.isEmpty()) return BLACK
            val digits = hex.removePrefix("#").take(8)
            require(digits.isNotEmpty()) { "Invalid color code: $hex" }
            val width = if (digits.length <= 4) 1 else 2
            fun channel(index: Int, default: Float = 0f): Float {
                val start = index * width
                if (start >= digits.length) return default
                val high = digits[start].digitToInt(16)
                if (width == 1) return (high * 17) / 255f
                if (start == digits.lastIndex) return high / 255f
                return (high * 16 + digits[start + 1].digitToInt(16)) / 255f
            }
            return Color(channel(0), channel(1), channel(2), channel(3, 1f))
        }

        fun fromHexOrNull(hex: String): Color? = try {
            fromHex(hex)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /**
     * Color in HSV (hue, saturation, value) color space. Hue is in degrees (range: 0..360), saturation and value
     * are normalized (range: 0..1).
     */
    data class Hsv(val h: Float, val s: Float, val v: Float) {

        /**
         * Returns a new Hsv color with the hue shifted by the given amount.
         * This is equivalent to Hsv(h + hueShift, s, v).
         */
        fun shiftHue(hueShift: Float): Hsv {
            val shifted = (h + hueShift) % 360f
            return Hsv(if (shifted < 0f) shifted + 360f else shifted, s, v)
        }

        /**
         * Returns a new Hsv color with the saturation shifted by the given amount.
         * This is equivalent to Hsv(h, s + satShift, v).
         */
        fun shiftSaturation(satShift: Float): Hsv {
            return Hsv(h, (s + satShift).clamp(), v)
        }

        /**
         * Returns a new Hsv color with the value shifted by the given amount.
         * This is equivalent to Hsv(h, s, v + valShift).
         */
        fun shiftValue(valShift: Float): Hsv {
            return Hsv(h, s, (v + valShift).clamp())
        }

        fun toSrgb(result: MutableColor = MutableColor(), a: Float = 1f): MutableColor {
            var hue = h % 360f
            if (hue < 0) {
                hue += 360f
            }
            val hi = (hue / 60.0f).toInt()
            val f = hue / 60.0f - hi
            val p = v * (1 - s)
            val q = v * (1 - s * f)
            val t = v * (1 - s * (1 - f))

            return when (hi) {
                1 -> result.set(q, v, p, a)
                2 -> result.set(p, v, t, a)
                3 -> result.set(p, q, v, a)
                4 -> result.set(t, p, v, a)
                5 -> result.set(v, p, q, a)
                else -> result.set(v, t, p, a)
            }
        }

        fun toLinearRgb(result: MutableColor = MutableColor(), a: Float = 1f): MutableColor {
            return toSrgb(result, a).toLinear(result)
        }
    }

    /**
     * Color in Oklab colorspace: https://bottosson.github.io/posts/oklab/
     * - l: Lightness
     * - a: green / red
     * - b: blue / yellow
     */
    data class Oklab(val l: Float, val a: Float, val b: Float) {
        val chroma: Float
            get() = sqrt(a * a + b * b)
        val hue: Float
            get() = atan2(b, a).toDeg()

        /**
         * Returns a new Oklab color with the hue shifted by the given amount.
         */
        fun shiftHue(hueShift: Float): Oklab {
            return fromHueChroma(l, hue + hueShift, chroma)
        }

        /**
         * Returns a new Oklab color with the chroma shifted by the given amount.
         */
        fun shiftChroma(chromaShift: Float): Oklab {
            return fromHueChroma(l, hue, chroma + chromaShift)
        }

        /**
         * Returns a new Oklab color with the lightness shifted by the given amount.
         */
        fun shiftLightness(lightnessShift: Float): Oklab {
            return Oklab(l + lightnessShift, a, b)
        }

        fun toLinearRgb(result: MutableColor = MutableColor(), a: Float = 1f): MutableColor {
            val l = this.l + 0.39633778f * this.a + 0.2158038f * b
            val m = this.l - 0.10556135f * this.a - 0.0638542f * b
            val s = this.l - 0.08948418f * this.a - 1.2914855f * b

            val lt = l * l * l
            val mt = m * m * m
            val st = s * s * s

            return result.set(
                r = (+4.076742f * lt - 3.3077116f * mt + 0.2309700f * st).clamp(),
                g = (-1.268438f * lt + 2.6097574f * mt - 0.3413194f * st).clamp(),
                b = (-0.004196f * lt - 0.7034186f * mt + 1.7076147f * st).clamp(),
                a = a
            )
        }

        fun toSrgb(result: MutableColor = MutableColor(), a: Float = 1f): MutableColor {
            return toLinearRgb(result, a).toSrgb(result)
        }

        companion object {
            fun fromHueChroma(l: Float, hue: Float, chroma: Float): Oklab {
                val rad = hue.toRad()
                val a = chroma * cos(rad)
                val b = chroma * sin(rad)
                return Oklab(l, a, b)
            }
        }
    }
}

fun Color(hex: String): Color = Color.fromHex(hex)

open class MutableColor(override var r: Float, override var g: Float, override var b: Float, override var a: Float) : Color(r, g, b, a) {

    constructor() : this(0f, 0f, 0f, 1f)
    constructor(color: Color) : this(color.r, color.g, color.b, color.a)
    constructor(rgb: Vec3f, a: Float) : this(rgb.x, rgb.y, rgb.z, a)

    open fun set(r: Float, g: Float, b: Float, a: Float): MutableColor {
        this.r = r
        this.g = g
        this.b = b
        this.a = a
        return this
    }

    fun set(other: Color): MutableColor = set(other.r, other.g, other.b, other.a)

    fun set(rgb: Vec3f, a: Float): MutableColor = set(rgb.x, rgb.y, rgb.z, a)

    fun set(that: Vec4f): MutableColor = set(that.x, that.y, that.z, that.w)

    /**
     * Inplace operation: Multiplies this color's rgb channels by the given factor leaving the alpha channel unchanged.
     */
    fun mulRgb(factor: Float): MutableColor = set(r * factor, g * factor, b * factor, a)
}
