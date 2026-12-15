package ru.hollowhorizon.hollowengine.common.vfx

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

/**
 * A full-screen pass over the frame while the node is on: a core shader drawn over the whole screen,
 * reading the frame so far as `SceneColor` and its depth as `SceneDepth`.
 *
 * How strong it is, and whether it fades with distance, is up to the uniforms the author declares:
 * an expression such as `1 - n.camera_distance / 32` makes it weaker the farther away the node is.
 */
@Registerable
@Syncable
@EditorName("hollowengine.gui.vfx.node_post_effect")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_post_effect.svg")
@SerialName("hollowengine:vfx/post_effect")
@EditorCategory("hollowengine.gui.component_categories.environment")
class VfxPostEffectSpec(
    /**
     * `namespace:path` of `assets/namespace/shaders/core/path.json`, or the location of a post effect
     * made in the shader graph editor, `namespace:materials/post/vignette.material`.
     */
    var shader: String = "hollowengine:vfx/post/grayscale",
    var uniforms: List<VfxUniformSpec> = listOf(VfxUniformSpec("Strength", VfxUniformValue.Scalar(VfxValue.ONE))),
    var samplers: List<VfxSamplerSpec> = emptyList(),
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
@EditorName("hollowengine.gui.vfx.node_camera_shake")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_camera_shake.svg")
@SerialName("hollowengine:vfx/camera_shake")
@EditorCategory("hollowengine.gui.component_categories.environment")
class VfxCameraShakeSpec(
    var strength: VfxValue = VfxValue.ONE,
    /** Shakes per second. */
    var frequency: VfxValue = VfxValue.Const(14f),
    /** The widest swing in degrees: pitch, yaw and roll. */
    var amplitude: Vec3f = Vec3f(1.5f, 1.5f, 0.75f),
) : VfxNodeSpec() {
    override fun expressions(): List<String> = strength.sources() + frequency.sources()
}

/**
 * Paints the sky while the node is on: a core shader drawn on the far plane, so it covers only what
 * nothing else stands in front of. Terrain, entities and clouds stay over it.
 */
@Registerable
@Syncable
@EditorName("hollowengine.gui.vfx.node_sky")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_sky.svg")
@SerialName("hollowengine:vfx/sky")
@EditorCategory("hollowengine.gui.component_categories.environment")
class VfxSkySpec(
    /** `namespace:path` of `assets/namespace/shaders/core/path.json`. */
    var shader: String = "hollowengine:vfx/sky/shockwave",
    var uniforms: List<VfxUniformSpec> = emptyList(),
    var samplers: List<VfxSamplerSpec> = emptyList(),
) : VfxNodeSpec() {
    override fun expressions(): List<String> = uniforms.flatMap { it.value.sources() }
}
