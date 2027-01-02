package ru.hollowhorizon.hollowengine.common.vfx

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.ui.scene.SurfaceAudience
import ru.hollowhorizon.hollowengine.common.ui.scene.ViewInfluence
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

/** Source radius in blocks. A point source only tests its center. */
@Serializable
@SchemaType
data class VfxViewSettings(
    val audience: SurfaceAudience = SurfaceAudience.Spatial,
    val influence: ViewInfluence = ViewInfluence.Unrestricted,
    @EditorName(Lang.Hollowengine.Gui.Vfx.SOURCE_RADIUS)
    val radius: Float = 0f,
)

/**
 * A full-screen pass over the frame while the node is on: a core shader drawn over the whole screen,
 * reading the frame so far as `SceneColor` and its depth as `SceneDepth`.
 *
 * The view weight blends the final pass. Uniform expressions can also use `n.camera_distance`.
 */
@Registerable
@Syncable
@EditorName(Lang.Hollowengine.Gui.Vfx.NODE_POST_EFFECT)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Vfx.NODE_POST_EFFECT_ID)
@SerialName("hollowengine:vfx/post_effect")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.ENVIRONMENT)
class VfxPostEffectSpec(
    /**
     * `namespace:path` of `assets/namespace/shaders/core/path.json`, or the location of a post effect
     * made in the shader graph editor, `namespace:materials/post/vignette.post`.
     */
    var shader: String = "hollowengine:vfx/post/grayscale",
    var uniforms: List<VfxUniformSpec> = listOf(VfxUniformSpec("Strength", VfxUniformValue.Scalar(VfxValue.ONE))),
    var samplers: List<VfxSamplerSpec> = emptyList(),
    var view: VfxViewSettings = VfxViewSettings(),
) : VfxNodeSpec() {
    override fun expressions(): List<String> = uniforms.flatMap { it.value.sources() }
}

/**
 * Shakes the camera of whoever sees the effect while the node is on.
 *
 * [strength] scales everything and is the place for a distance falloff, such as
 * `1 - n.camera_distance / 24`.
 */
@Registerable
@Syncable
@EditorName(Lang.Hollowengine.Gui.Vfx.NODE_CAMERA_SHAKE)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Vfx.NODE_CAMERA_SHAKE_ID)
@SerialName("hollowengine:vfx/camera_shake")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.ENVIRONMENT)
class VfxCameraShakeSpec(
    var strength: VfxValue = VfxValue.ONE,
    /** Shakes per second. */
    var frequency: VfxValue = VfxValue.Const(14f),
    /** The widest swing in degrees: pitch, yaw and roll. */
    var amplitude: Vec3f = Vec3f(1.5f, 1.5f, 0.75f),
    var view: VfxViewSettings = VfxViewSettings(),
) : VfxNodeSpec() {
    override fun expressions(): List<String> = strength.sources() + frequency.sources()
}

/**
 * Paints the sky while the node is on: a core shader drawn on the far plane, so it covers only what
 * nothing else stands in front of. Terrain, entities and clouds stay over it.
 */
@Registerable
@Syncable
@EditorName(Lang.Hollowengine.Gui.Vfx.NODE_SKY)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Vfx.NODE_SKY_ID)
@SerialName("hollowengine:vfx/sky")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.ENVIRONMENT)
class VfxSkySpec(
    /** `namespace:path` of `assets/namespace/shaders/core/path.json`. */
    var shader: String = "hollowengine:vfx/sky/shockwave",
    var uniforms: List<VfxUniformSpec> = emptyList(),
    var samplers: List<VfxSamplerSpec> = emptyList(),
) : VfxNodeSpec() {
    override fun expressions(): List<String> = uniforms.flatMap { it.value.sources() }
}
