package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.generated.Lang

internal const val LIGHT_SHADOWS_LANG = Lang.Hollowengine.Component.Hollowengine.Light.SHADOWS

/** Distances are in blocks. Null range follows the light, null update interval lets the renderer schedule updates. */
@Serializable
@SchemaType
data class LightShadows(
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Light.Shadows.ENABLED)
    val enabled: Boolean = false,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Light.Shadows.COLOR)
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Light.Shadows.COLOR_HINT)
    val color: Color = Color.BLACK,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Light.Shadows.RANGE)
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Light.Shadows.RANGE_HINT)
    @EditorRange(min = 0.0)
    val range: Float? = null,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Light.Shadows.RADIUS)
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Light.Shadows.RADIUS_HINT)
    @EditorRange(min = 0.0)
    val sourceRadius: Float = 0.05f,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Light.Shadows.INTERVAL)
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Light.Shadows.INTERVAL_HINT)
    @EditorRange(min = 1.0)
    @EditorNotAnimated
    val updateInterval: Int? = null,
) {
    fun effectiveRange(lightRange: Float): Float {
        if (!enabled || !lightRange.isFinite() || lightRange <= 0f) return 0f
        val distance = range ?: return lightRange
        return if (distance.isFinite()) distance.coerceIn(0f, lightRange) else 0f
    }
}
