package ru.hollowhorizon.hollowengine.client.ui.ide.timeline

import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.common.animation.DiscreteValue
import ru.hollowhorizon.hollowengine.common.animation.CurveInterpolation
import ru.hollowhorizon.hollowengine.common.animation.CurveKey
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.*
import kotlin.math.sqrt
import ru.hollowhorizon.hollowengine.generated.Lang

/** Axis colors shared by every property type. */
object ChannelColors {
    val X = Color("E06C75")
    val Y = Color("98C379")
    val Z = Color("61AFEF")
    val W = Color("C678DD")
    val SCALAR = Color("E5C07B")
}

/** A single number: FOV, a weight, a speed. [bounds] is what the number is allowed to be. */
class FloatPropertyType(
    name: String = "Value",
    private val bounds: ChannelBounds = ChannelBounds.Unbounded,
) : PropertyType<Float> {
    override val id = ID
    override val channels = listOf(ChannelSpec(name, ChannelColors.SCALAR))

    override fun bounds(channel: Int) = bounds

    override fun decompose(value: Float, into: FloatArray) {
        into[0] = value
    }

    override fun compose(values: FloatArray): Float = values[0]

    companion object {
        const val ID = "float"
    }
}

/** A position or an offset. */
class TranslationPropertyType : PropertyType<Vec3f> {
    override val id = ID
    override val channels = listOf(
        ChannelSpec("X", ChannelColors.X),
        ChannelSpec("Y", ChannelColors.Y),
        ChannelSpec("Z", ChannelColors.Z),
    )

    override fun decompose(value: Vec3f, into: FloatArray) {
        into[0] = value.x
        into[1] = value.y
        into[2] = value.z
    }

    override fun compose(values: FloatArray): Vec3f = Vec3f(values[0], values[1], values[2])

    companion object {
        const val ID = "translation"
    }
}

enum class RotationMode {
    EULER, QUATERNION
}

class RotationPropertyType(val mode: RotationMode = RotationMode.EULER) : PropertyType<Vec3f> {
    override val id = ID

    override val channels = when (mode) {
        RotationMode.EULER -> listOf(
            ChannelSpec("Pitch", ChannelColors.X, isAngle = true),
            ChannelSpec("Yaw", ChannelColors.Y, isAngle = true),
            ChannelSpec("Roll", ChannelColors.Z, isAngle = true),
        )

        RotationMode.QUATERNION -> listOf(
            ChannelSpec("X", ChannelColors.X),
            ChannelSpec("Y", ChannelColors.Y),
            ChannelSpec("Z", ChannelColors.Z),
            ChannelSpec("W", ChannelColors.W),
        )
    }


    override val isChannelSpaceLinear = mode == RotationMode.EULER

    override fun decompose(value: Vec3f, into: FloatArray) {
        when (mode) {
            RotationMode.EULER -> {
                into[0] = value.x
                into[1] = value.y
                into[2] = value.z
            }

            RotationMode.QUATERNION -> {
                val quat = cameraRotation(value.x, value.y, value.z)
                into[0] = quat.x
                into[1] = quat.y
                into[2] = quat.z
                into[3] = quat.w
            }
        }
    }

    override fun compose(values: FloatArray): Vec3f = when (mode) {
        RotationMode.EULER -> Vec3f(values[0], values[1], values[2])
        RotationMode.QUATERNION -> normalized(values[0], values[1], values[2], values[3]).toCameraEulers()
    }

    private fun normalized(x: Float, y: Float, z: Float, w: Float): QuatF {
        val length = sqrt(x * x + y * y + z * z + w * w)
        if (length <= 1e-6f) return QuatF.IDENTITY
        return QuatF(x / length, y / length, z / length, w / length)
    }

    companion object {
        const val ID = "rotation"
    }
}

fun cameraRotation(pitch: Float, yaw: Float, roll: Float): QuatF =
    MutableQuatF().rotateByEulers(Vec3f(pitch, yaw, roll))

fun QuatF.toCameraEulers(): Vec3f = toEulers()

fun AnimProperty<*>.setRotationMode(mode: RotationMode) {
    val current = type as? RotationPropertyType ?: return
    if (current.mode == mode) return
    @Suppress("UNCHECKED_CAST") (this as AnimProperty<Vec3f>).retype(RotationPropertyType(mode))
}

/** On or off, held between keys; the editor draws it as a step curve and never interpolates it. */
internal class DiscretePropertyType(
    name: String,
    current: Any? = null,
    val editor: @Composable (DiscreteValue, (DiscreteValue) -> Unit) -> Unit,
) : TimelineValueType<DiscreteValue> {
    override val id = (current as? Enum<*>)?.declaringJavaClass?.name ?: "discrete"
    override val channels = listOf(ChannelSpec(name, ChannelColors.SCALAR, sampling = ChannelSampling.DISCRETE))

    override fun sample(curves: List<ChannelCurve>, time: Float, defaultValue: DiscreteValue): DiscreteValue {
        val curve = curves.single()
        if (!curve.isVisible) return defaultValue
        return curve.keyframes.lastOrNull { it.time <= time }?.discrete ?: defaultValue
    }
}

internal object TogglePropertyType : PropertyType<Float> {
    override val id = "toggle"

    override val channels = listOf(
        ChannelSpec(
            name = "On",
            color = ChannelColors.SCALAR,
            sampling = ChannelSampling.DISCRETE,
            valueOptions = listOf(
                ChannelValueOption(0f, Lang.Hollowengine.Gui.Vfx.OFF),
                ChannelValueOption(1f, Lang.Hollowengine.Gui.Vfx.ON),
            ),
        ),
    )

    override fun decompose(value: Float, into: FloatArray) {
        into[0] = value
    }

    override fun compose(values: FloatArray): Float = if (values[0] >= 0.5f) 1f else 0f
}

/** Red, green, blue and alpha as four curves, the way a color is keyed. */
internal object ColorChannelsPropertyType : PropertyType<FloatArray> {
    override val id = "color"

    override val channels = listOf(
        ChannelSpec(name = "R", color = Color("E06C75")),
        ChannelSpec(name = "G", color = Color("98C379")),
        ChannelSpec(name = "B", color = Color("61AFEF")),
        ChannelSpec(name = "A", color = Color("ABB2BF")),
    )

    override fun decompose(value: FloatArray, into: FloatArray) {
        for (channel in 0 until 4) into[channel] = value.getOrElse(channel) { 1f }
    }

    override fun compose(values: FloatArray): FloatArray = values.copyOf(4)
}

internal fun CurveKey.toEditor(): Keyframe = Keyframe(
    time = time,
    value = value,
    interpolation = interpolation,
    handleMode = handles,
    incoming = KeyTangent(inTime, inValue),
    outgoing = KeyTangent(outTime, outValue),
)

/** A key as stored in `.anim` or curve assets. */
internal fun Keyframe.toStored(curve: ChannelCurve): CurveKey {
    val tangents = curve.effectiveTangents(this)
    return CurveKey(
        time = time,
        value = value,
        interpolation = interpolation,
        inTime = tangents.incoming.time,
        inValue = tangents.incoming.value,
        outTime = tangents.outgoing.time,
        outValue = tangents.outgoing.value,
        handles = handleMode,
    )
}
