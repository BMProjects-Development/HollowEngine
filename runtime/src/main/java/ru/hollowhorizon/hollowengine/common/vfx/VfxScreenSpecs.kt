package ru.hollowhorizon.hollowengine.common.vfx

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxCameraShake
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxPostEffectNode
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxSkyNode
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.Runtime
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.VfxAnimatables.scalar

/**
 * A full-screen pass over the frame while the node is on: a core shader drawn over the whole screen,
 * reading the frame so far as `SceneColor` and its depth as `SceneDepth`.
 *
 * How strong it is, and whether it fades with distance, is up to the uniforms the author declares:
 * an expression such as `1 - n.camera_distance / 32` makes it weaker the farther away the node is.
 */
@Serializable
@Registerable
@Syncable
@Runtime(VfxPostEffectNode::class, LogicalSide.CLIENT)
@EditorName("hollowengine.gui.vfx.node_post_effect")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_post_effect.svg")
@SerialName("hollowengine:vfx/post_effect")
data class VfxPostEffectSpec(
    /**
     * `namespace:path` of `assets/namespace/shaders/core/path.json`, or the location of a post effect
     * made in the shader graph editor, `namespace:materials/post/vignette.material`.
     */
    val shader: String = "hollowengine:vfx/post/grayscale",
    val uniforms: List<VfxUniformSpec> = listOf(VfxUniformSpec("Strength", VfxUniformValue.Scalar(VfxValue.ONE))),
    val samplers: List<VfxSamplerSpec> = emptyList(),
) : VfxNodeSpec() {
    override fun expressions(): List<String> = uniforms.flatMap { it.value.sources() }

    override fun animatables(): List<VfxAnimatable> = uniforms.animatables()
}

/**
 * Shakes the camera of whoever sees the effect while the node is on.
 *
 * [strength] scales everything and is the place for a distance falloff, such as
 * `1 - n.camera_distance / 24`.
 */
@Serializable
@Registerable
@Syncable
@Runtime(VfxCameraShake::class, LogicalSide.CLIENT)
@EditorName("hollowengine.gui.vfx.node_camera_shake")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_camera_shake.svg")
@SerialName("hollowengine:vfx/camera_shake")
data class VfxCameraShakeSpec(
    val strength: VfxValue = VfxValue.ONE,
    /** Shakes per second. */
    val frequency: VfxValue = VfxValue.Const(14f),
    /** The widest swing in degrees: pitch, yaw and roll. */
    val amplitude: Vec3f = Vec3f(1.5f, 1.5f, 0.75f),
) : VfxNodeSpec() {
    override fun expressions(): List<String> = strength.sources() + frequency.sources()

    override fun animatables(): List<VfxAnimatable> = listOf(
        scalar(VfxProperty.SHAKE_STRENGTH, "shake_strength", strength),
        scalar(VfxProperty.SHAKE_FREQUENCY, "shake_frequency", frequency),
    )
}

/**
 * Paints the sky while the node is on: a core shader drawn on the far plane, so it covers only what
 * nothing else stands in front of. Terrain, entities and clouds stay over it.
 */
@Serializable
@Registerable
@Syncable
@Runtime(VfxSkyNode::class, LogicalSide.CLIENT)
@EditorName("hollowengine.gui.vfx.node_sky")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_sky.svg")
@SerialName("hollowengine:vfx/sky")
data class VfxSkySpec(
    /** `namespace:path` of `assets/namespace/shaders/core/path.json`. */
    val shader: String = "hollowengine:vfx/sky/shockwave",
    val uniforms: List<VfxUniformSpec> = emptyList(),
    val samplers: List<VfxSamplerSpec> = emptyList(),
) : VfxNodeSpec() {
    override fun expressions(): List<String> = uniforms.flatMap { it.value.sources() }

    override fun animatables(): List<VfxAnimatable> = uniforms.animatables()
}
