package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.animation.ClipTimed
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorDefault
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorDescription
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorNotAnimated
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorRange
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorWidget
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorWidgets
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.models.textureInputs
import ru.hollowhorizon.hollowengine.common.textures.TextureConsumer
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.utils.Color
import kotlin.math.sqrt
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

/**
 * Range is in blocks, independent of model scale. Color is sRGB with an intensity fade.
 * [range] is null until the first manual edit and retained while automatic range is active.
 */
sealed class LightSource(
    var color: Color,
    @EditorRange(min = 0.0) var intensity: Float,
    @EditorRange(min = 0.0) var range: Float?,
) : Component(), TextureConsumer, ClipTimed {
    @EditorNotAnimated
    @EditorWidget(EditorWidgets.LIGHT_RANGE)
    var autoRange: Boolean = range == null

    abstract var shadows: LightShadows
    abstract var volume: LightMedium

    override fun textureInputs() = volume.material.textureInputs()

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

    companion object {
        const val DEFAULT_INTENSITY = 1f
        private const val IRRADIANCE_CUTOFF = 1.0 / 64.0

        fun automaticRange(intensity: Float): Float =
            if (intensity.isFinite() && intensity > 0f) sqrt(intensity / IRRADIANCE_CUTOFF).toFloat() else 0f
    }
}

internal const val MEDIUM_LANG = Lang.Hollowengine.Gui.LIGHT_VOLUME
const val DEFAULT_BEAM_MATERIAL = Assets.Hollowengine.Materials.LIGHT_BEAM_ID

/** A beam scatters only its owner's light. A shared medium also attenuates the scene. */
@Serializable
@SchemaType
data class LightMedium(
    @EditorName(Lang.Hollowengine.Gui.LightVolume.ENABLED) val enabled: Boolean = false,
    @EditorName(Lang.Hollowengine.Gui.LightVolume.SHARED) val shared: Boolean = false,
    @EditorName(Lang.Hollowengine.Gui.LightVolume.MATERIAL) val material: MaterialRef = MaterialRef.Inline(MaterialSpec(DEFAULT_BEAM_MATERIAL)),
)

@Registerable
@Syncable
@SerialName("hollowengine:point_light")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.ENVIRONMENT)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.LIGHT_POINT_ID)
class PointLight(
    color: Color = Color.WHITE,
    intensity: Float = LightSource.DEFAULT_INTENSITY,
    range: Float? = null,
    @EditorName(LIGHT_SHADOWS_LANG) @EditorWidget(EditorWidgets.LIGHT_SHADOWS)
    override var shadows: LightShadows = LightShadows(),
    @EditorName(MEDIUM_LANG) @EditorWidget(EditorWidgets.LIGHT_MEDIUM)
    override var volume: LightMedium = LightMedium(),
) : LightSource(color, intensity, range)

private const val PROJECTION_LANG = Lang.Hollowengine.Component.Hollowengine.SpotLight.PROJECTION

/** Vertical field of view in degrees. The image follows local +Y and keeps its aspect ratio by default. */
@Serializable
@SchemaType
data class LightProjection(
    @EditorName(Lang.Hollowengine.Component.Hollowengine.SpotLight.Projection.TEXTURE)
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.SpotLight.Projection.TEXTURE_HINT)
    val texture: TextureSource = TextureSource.Asset(""),
    @EditorName(Lang.Hollowengine.Component.Hollowengine.SpotLight.Projection.FOV)
    @EditorRange(min = MIN_FOV, max = MAX_FOV, slider = true)
    val fieldOfView: Float = 45f,
    @EditorName(Lang.Hollowengine.Component.Hollowengine.SpotLight.Projection.ASPECT)
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.SpotLight.Projection.ASPECT_HINT)
    @EditorDefault("1.0")
    @EditorRange(min = 0.001)
    val aspectRatio: Float? = null,
) {
    companion object {
        internal const val MIN_FOV = 1.0
        internal const val MAX_FOV = 179.0
    }
}

/** Half-angles in degrees from local -Z. A projection replaces the circular cone with a rectangular beam. */
@Registerable
@Syncable
@SerialName("hollowengine:spot_light")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.ENVIRONMENT)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.LIGHT_SPOT_ID)
@EditorDescription(Lang.Hollowengine.Component.Hollowengine.SpotLight.HINT)
class SpotLight(
    color: Color = Color.WHITE,
    intensity: Float = LightSource.DEFAULT_INTENSITY,
    range: Float? = null,
    @EditorRange(min = 0.0, max = 90.0, slider = true) var innerAngle: Float = 20f,
    @EditorRange(min = 0.0, max = 90.0, slider = true) var outerAngle: Float = 30f,
    @EditorName(LIGHT_SHADOWS_LANG) @EditorWidget(EditorWidgets.LIGHT_SHADOWS)
    override var shadows: LightShadows = LightShadows(),
    @EditorName(PROJECTION_LANG)
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.SpotLight.Projection.HINT)
    var projection: LightProjection? = null,
    @EditorName(MEDIUM_LANG) @EditorWidget(EditorWidgets.LIGHT_MEDIUM)
    override var volume: LightMedium = LightMedium(),
) : LightSource(color, intensity, range) {
    override fun textureInputs() = super.textureInputs() + listOfNotNull(projection?.texture)
}
