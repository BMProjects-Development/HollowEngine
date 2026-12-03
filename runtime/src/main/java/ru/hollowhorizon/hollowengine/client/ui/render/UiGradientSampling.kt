package ru.hollowhorizon.hollowengine.client.ui.render

import ru.hollowhorizon.hollowengine.client.ui.UiColor
import ru.hollowhorizon.hollowengine.client.ui.style.UiGradientStop
import ru.hollowhorizon.hollowengine.client.ui.style.linearGradientRadians
import ru.hollowhorizon.hollowengine.common.utils.sampleGradientStops
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

internal fun gradientColorAt(
    x: Float,
    y: Float,
    width: Float,
    height: Float,
    angleDegrees: Float,
    stops: List<UiGradientStop>,
): UiColor {
    if (stops.isEmpty()) return UiColor.Transparent
    if (stops.size == 1) return stops.first().color
    val radians = linearGradientRadians(angleDegrees)
    val directionX = cos(radians).toFloat()
    val directionY = sin(radians).toFloat()
    val projection = (x - width * 0.5f) * directionX + (y - height * 0.5f) * directionY
    val extent = abs(directionX) * width * 0.5f + abs(directionY) * height * 0.5f
    val offset = if (extent <= 0f) 0f else (projection / extent + 1f) * 0.5f
    return sampleGradientStops(
        stops,
        offset.coerceIn(0f, 1f),
        UiColor.Transparent,
        UiGradientStop::offset,
        UiGradientStop::color,
        UiColor::interpolate,
    )
}
