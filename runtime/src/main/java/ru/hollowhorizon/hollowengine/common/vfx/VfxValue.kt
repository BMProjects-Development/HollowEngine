package ru.hollowhorizon.hollowengine.common.vfx

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.schema.SchemaCopyable
import ru.hollowhorizon.hollowengine.common.animation.AnimCurve
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.ColorGradient

/**
 * What a number in an effect may be driven by.
 */
@Serializable
sealed interface VfxValue : SchemaCopyable {
    override fun copyForSchema(): VfxValue = when (this) {
        is Const, is Range, is Expr -> this
        is OverTime -> copy(curve = curve.copy(keys = curve.keys.toList()))
    }

    /** One number, and the only shape that folds away entirely at load time. */
    @Serializable
    @SerialName("const")
    data class Const(val value: Float = 0f) : VfxValue

    /** A number picked uniformly between two bounds, once per evaluation. */
    @Serializable
    @SerialName("range")
    data class Range(val from: Float = 0f, val to: Float = 1f) : VfxValue

    /** A curve read at [input], scaled by [scale]. */
    @Serializable
    @SerialName("curve")
    data class OverTime(
        val curve: AnimCurve = AnimCurve(),
        val scale: Float = 1f,
        val input: VfxCurveInput = VfxCurveInput.LIFETIME,
    ) : VfxValue

    /** An expression in the VFX dialect, such as `p.speed * 0.5` or `d.charge`. */
    @Serializable
    @SerialName("expr")
    data class Expr(val source: String = "") : VfxValue

    companion object {
        val ZERO = Const(0f)
        val ONE = Const(1f)

        fun of(value: Float): VfxValue = when (value) {
            0f -> ZERO
            1f -> ONE
            else -> Const(value)
        }
    }
}

/**
 * What the horizontal axis of a curve or a gradient reads.
 */
@Serializable
enum class VfxCurveInput {
    /**
     * Age over lifetime, 0 at spawn and 1 as the particle dies.
     */
    LIFETIME,

    /** Age in seconds, for effects that should not stretch with lifetime. */
    PARTICLE_AGE,

    /** Seconds since the emitter started its current loop. */
    EMITTER_AGE,

    /** Seconds since the effect began playing. */
    EFFECT_TIME,

    /** Speed in blocks per second, for "faster means bigger" curves. */
    SPEED,

    /** The particle's own random number, 0 to 1: a pick along the curve that holds for its whole life. */
    RANDOM,

    /** The random number of the particle a sub-emitter spawned this one from; 0 elsewhere. */
    PARENT_RANDOM,
}

/** Three [VfxValue]s that together make a vector: an offset, a velocity, a rotation, a size. */
@Serializable
data class VfxVec3Value(
    val x: VfxValue = VfxValue.ZERO,
    val y: VfxValue = VfxValue.ZERO,
    val z: VfxValue = VfxValue.ZERO,
) : SchemaCopyable {
    override fun copyForSchema() = VfxVec3Value(x.copyForSchema(), y.copyForSchema(), z.copyForSchema())

    companion object {
        val ZERO = VfxVec3Value()
        val ONE = VfxVec3Value(VfxValue.ONE, VfxValue.ONE, VfxValue.ONE)

        fun of(x: Float, y: Float, z: Float) = VfxVec3Value(VfxValue.of(x), VfxValue.of(y), VfxValue.of(z))

        fun all(value: Float) = of(value, value, value)
    }
}

/** How a color property is authored. */
@Serializable
sealed interface VfxColorValue : SchemaCopyable {
    override fun copyForSchema(): VfxColorValue = when (this) {
        is Solid -> copy(color = color.copy())
        is Gradient -> copy(gradient = gradient.copy(stops = gradient.stops.map { it.copy(color = it.color.copy()) }))
        is Channels -> Channels(r.copyForSchema(), g.copyForSchema(), b.copyForSchema(), a.copyForSchema())
    }

    @Serializable
    @SerialName("solid")
    data class Solid(val color: Color = Color.WHITE) : VfxColorValue

    @Serializable
    @SerialName("gradient")
    data class Gradient(
        val gradient: ColorGradient = ColorGradient.fade(),
        val input: VfxCurveInput = VfxCurveInput.LIFETIME,
    ) : VfxColorValue

    /** Per-channel values, for colors that follow something the other shapes cannot reach. */
    @Serializable
    @SerialName("channels")
    data class Channels(
        val r: VfxValue = VfxValue.ONE,
        val g: VfxValue = VfxValue.ONE,
        val b: VfxValue = VfxValue.ONE,
        val a: VfxValue = VfxValue.ONE,
    ) : VfxColorValue

    companion object {
        val WHITE = Solid()
    }
}

fun VfxValue.constantOr(fallback: Float): Float = when (this) {
    is VfxValue.Const -> value
    is VfxValue.Range -> (from + to) * 0.5f
    is VfxValue.OverTime -> curve.valueAt(0f, fallback) * scale
    is VfxValue.Expr -> fallback
}

fun VfxVec3Value.constants(fallback: Float = 0f): FloatArray =
    floatArrayOf(x.constantOr(fallback), y.constantOr(fallback), z.constantOr(fallback))

fun VfxColorValue.constants(): FloatArray = when (this) {
    is VfxColorValue.Solid -> floatArrayOf(color.r, color.g, color.b, color.a)
    is VfxColorValue.Gradient -> gradient.colorAt(0f).let { floatArrayOf(it.r, it.g, it.b, it.a) }
    is VfxColorValue.Channels -> floatArrayOf(r.constantOr(1f), g.constantOr(1f), b.constantOr(1f), a.constantOr(1f))
}

/** The expression sources inside a value, for compilation. */
fun VfxValue.sources(): List<String> = when (this) {
    is VfxValue.Expr -> listOf(source).filter { it.isNotBlank() }
    else -> emptyList()
}

fun VfxVec3Value.sources(): List<String> = x.sources() + y.sources() + z.sources()

fun VfxColorValue.sources(): List<String> = when (this) {
    is VfxColorValue.Channels -> r.sources() + g.sources() + b.sources() + a.sources()
    else -> emptyList()
}
