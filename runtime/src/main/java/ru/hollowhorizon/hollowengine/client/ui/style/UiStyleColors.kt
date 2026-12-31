package ru.hollowhorizon.hollowengine.client.ui.style

import ru.hollowhorizon.hollowengine.client.ui.text.*
import ru.hollowhorizon.hollowengine.common.utils.Color

/** Capture reusable color buffers when a modifier or a canvas command takes ownership. */
internal fun UiPaint.snapshotColors(): UiPaint = when (this) {
    is UiPaint.Color -> if (color.isImmutable) this else copy(color = color.snapshot())
    is UiPaint.LinearGradient -> if (stops.hasMutableColors()) copy(stops = stops.snapshotColors()) else this
    is UiPaint.RadialGradient -> if (gradient.stops.hasMutableColors()) {
        copy(gradient = gradient.copy(stops = gradient.stops.snapshotColors()))
    } else this
    is UiPaint.Shader -> if (material.hasMutableColors()) copy(material = material.snapshotColors()) else this
    UiPaint.None, is UiPaint.Image -> this
}

private fun List<UiGradientStop>.hasMutableColors() = any { !it.color.isImmutable }

private fun List<UiGradientStop>.snapshotColors() = map {
    if (it.color.isImmutable) it else it.copy(color = it.color.snapshot())
}

internal fun UiShadow.snapshotColors() = if (color.isImmutable) this else copy(color = color.snapshot())

private fun UiFilterEffect.Shader.hasMutableColors() = colors.values.any { !it.isImmutable }

private fun UiFilterEffect.Shader.snapshotColors() = copy(colors = colors.mapValues { it.value.snapshot() })

internal fun UiFilterChain.snapshotColors(): UiFilterChain {
    if (effects.none { it is UiFilterEffect.Shader && it.hasMutableColors() }) return this
    return copy(effects = effects.map { if (it is UiFilterEffect.Shader) it.snapshotColors() else it })
}

internal fun UiTextEffect.snapshotColors(): UiTextEffect = when (this) {
    is Underline -> if (color?.isImmutable == false) copy(color = color.snapshot()) else this
    is Strikethrough -> if (color?.isImmutable == false) copy(color = color.snapshot()) else this
    is TextColor -> if (value.isImmutable) this else copy(value = value.snapshot())
    is Shadow -> if (color.isImmutable) this else copy(color = color.snapshot())
    is Outline -> if (color.isImmutable) this else copy(color = color.snapshot())
    is Glow -> if (color.isImmutable) this else copy(color = color.snapshot())
    is Gradient -> if (colors.all { it.isImmutable }) this else copy(colors = colors.map(Color::snapshot))
    else -> this
}
