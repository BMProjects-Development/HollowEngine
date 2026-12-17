package ru.hollowhorizon.hollowengine.client.ui.render

import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect

internal const val GRAYSCALE_MATERIAL = "hollowengine:materials/ui/grayscale.material"
internal const val MASK_MATERIAL = "hollowengine:materials/ui/linear_mask.material"
internal const val BLUR_MATERIAL = "hollowengine:materials/ui/blur.material"

internal val UiFilterEffect.graphPath: String
    get() = when (this) {
        is UiFilterEffect.Grayscale -> GRAYSCALE_MATERIAL
        is UiFilterEffect.LinearMask -> MASK_MATERIAL
        is UiFilterEffect.Blur -> BLUR_MATERIAL
        is UiFilterEffect.Shader -> name
    }

/** Lower the typed effects after HSS transitions and animation have resolved their values. */
internal fun UiFilterEffect.Grayscale.material() = UiFilterEffect.Shader(
    GRAYSCALE_MATERIAL, mapOf("Amount" to amount.coerceIn(0f, 1f)),
)

internal fun UiFilterEffect.LinearMask.material() = UiFilterEffect.Shader(
    MASK_MATERIAL, mapOf("Angle" to angle, "Count" to stops.size.toFloat()),
)

internal fun blurMaterial(radius: Float, x: Float, y: Float) = UiFilterEffect.Shader(
    BLUR_MATERIAL, mapOf("Radius" to radius), mapOf("Direction" to listOf(x, y)),
)
