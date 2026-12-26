package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import net.minecraft.nbt.ByteTag
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.api.schema.ComponentDataUpgrade
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorDescription
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorNotAnimated
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorRange
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorWidget
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorWidgets
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.nbt.NbtFormatNull
import kotlin.math.sqrt

/**
 * Range is in blocks, independent of model scale. Color is sRGB with an intensity fade.
 * [range] is null until the first manual edit and retained while automatic range is active.
 */
sealed class LightSource(
    var color: Color,
    @EditorRange(min = 0.0) var intensity: Float,
    @EditorRange(min = 0.0) var range: Float?,
) : Component(), ComponentDataUpgrade {
    @EditorNotAnimated
    @EditorWidget(EditorWidgets.LIGHT_RANGE)
    var autoRange: Boolean = range == null

    val effectiveRange: Float
        get() {
            val manual = range
            if (autoRange || manual == null) return automaticRange(intensity)
            return manual.takeIf { it.isFinite() && it > 0f } ?: 0f
        }

    fun useManualRange(blocks: Float = range ?: automaticRange(intensity)) {
        require(blocks.isFinite() && blocks >= 0f) { "Light range must be finite and nonnegative" }
        range = blocks
        autoRange = false
    }

    override fun upgradeFields(data: CompoundTag): CompoundTag {
        if (data.contains("autoRange")) return data
        val saved = data.get("range") ?: return data
        if (saved is ByteTag && saved.asByte == NbtFormatNull) return data
        return data.copy().apply { putBoolean("autoRange", false) }
    }

    companion object {
        const val DEFAULT_INTENSITY = 1f
        private const val IRRADIANCE_CUTOFF = 1.0 / 64.0

        fun automaticRange(intensity: Float): Float =
            if (intensity.isFinite() && intensity > 0f) sqrt(intensity / IRRADIANCE_CUTOFF).toFloat() else 0f
    }
}

@Registerable
@Syncable
@SerialName("hollowengine:point_light")
@EditorCategory("hollowengine.gui.component_categories.environment")
@EditorIcon("hollowengine:textures/gui/icons/light_point.svg")
class PointLight(
    color: Color = Color.WHITE,
    intensity: Float = LightSource.DEFAULT_INTENSITY,
    range: Float? = null,
) : LightSource(color, intensity, range)

/** Half-angles in degrees from the node's local -Z axis. Equal angles give a hard edge. */
@Registerable
@Syncable
@SerialName("hollowengine:spot_light")
@EditorCategory("hollowengine.gui.component_categories.environment")
@EditorIcon("hollowengine:textures/gui/icons/light_spot.svg")
@EditorDescription("hollowengine.component.hollowengine.spot_light.hint")
class SpotLight(
    color: Color = Color.WHITE,
    intensity: Float = LightSource.DEFAULT_INTENSITY,
    range: Float? = null,
    @EditorRange(min = 0.0, max = 90.0, slider = true) var innerAngle: Float = 20f,
    @EditorRange(min = 0.0, max = 90.0, slider = true) var outerAngle: Float = 30f,
) : LightSource(color, intensity, range)
