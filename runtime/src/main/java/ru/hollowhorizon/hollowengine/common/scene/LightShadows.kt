package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.utils.Color

internal const val LIGHT_SHADOWS_LANG = "hollowengine.component.hollowengine.light.shadows"

/** Distances are in blocks. Null range follows the light, null update interval lets the renderer schedule updates. */
@Serializable
@SchemaType
data class LightShadows(
    @EditorName("$LIGHT_SHADOWS_LANG.enabled")
    val enabled: Boolean = false,
    @EditorName("$LIGHT_SHADOWS_LANG.color")
    @EditorDescription("$LIGHT_SHADOWS_LANG.color_hint")
    val color: Color = Color.BLACK,
    @EditorName("$LIGHT_SHADOWS_LANG.range")
    @EditorDescription("$LIGHT_SHADOWS_LANG.range_hint")
    @EditorRange(min = 0.0)
    val range: Float? = null,
    @EditorName("$LIGHT_SHADOWS_LANG.radius")
    @EditorDescription("$LIGHT_SHADOWS_LANG.radius_hint")
    @EditorRange(min = 0.0)
    val sourceRadius: Float = 0.05f,
    @EditorName("$LIGHT_SHADOWS_LANG.interval")
    @EditorDescription("$LIGHT_SHADOWS_LANG.interval_hint")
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
