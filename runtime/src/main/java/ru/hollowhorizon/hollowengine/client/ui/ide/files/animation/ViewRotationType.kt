package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.*
import ru.hollowhorizon.hollowengine.common.animation.RotationChannels
import ru.hollowhorizon.hollowengine.common.animation.TrackEditing
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

internal class ViewRotationType(val format: RotationChannels) : PropertyType<Vec3f> {
    private val source = RotationPropertyType(
        if (format == RotationChannels.VIEW_QUATERNION) RotationMode.QUATERNION else RotationMode.EULER,
    )
    override val id = format.name
    override val channels = source.channels
    override val isChannelSpaceLinear = false
    override fun decompose(value: Vec3f, into: FloatArray) = source.decompose(format.fromXyz(value), into)
    override fun compose(values: FloatArray) =
        format.toXyz(Vec3f(values[0], values[1], values[2]), values.getOrElse(3) { 1f })
}

internal fun AnimProperty<*>.channelsFor(value: Vec3f, time: Float): FloatArray {
    val view = type as? ViewRotationType ?: return value.channels()
    val result = FloatArray(channels.size)
    view.decompose(value, result)
    if (view.format == RotationChannels.VIEW_QUATERNION) {
        var dot = 0f
        for (i in result.indices) {
            val base = if (i == 3) 1f else 0f
            val curve = curves[i]
            dot += result[i] * if (curve.isVisible) curve.valueAt(time, base) else base
        }
        if (dot < 0f) for (i in result.indices) result[i] = -result[i]
    }
    return result
}

internal fun AnimProperty<*>.editing() = TrackEditing(isVisible, isLocked)
internal fun AnimProperty<*>.restoreEditing(settings: TrackEditing) {
    isVisible = settings.visible
    isLocked = settings.locked
}
