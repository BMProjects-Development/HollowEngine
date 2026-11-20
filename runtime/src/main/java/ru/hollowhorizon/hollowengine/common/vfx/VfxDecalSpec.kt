package ru.hollowhorizon.hollowengine.common.vfx

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorHidden
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scripting.annotations.Attach
import ru.hollowhorizon.hollowengine.common.vfx.VfxAnimatables.color
import ru.hollowhorizon.hollowengine.common.vfx.VfxAnimatables.scalar

/**
 * A decal the effect casts down its node: once in its own place, or on every particle of the emitter it sits right
 * under, sized, turned and colored as the particle is, as blood splashes or footprints are.
 *
 * [opacity] and [tint] multiply those of [decal], and are the place for expressions and timeline tracks.
 */
@Serializable
@Registerable
@Syncable
@Attach(SceneObject::class)
@EditorName("hollowengine.gui.vfx.node_decal")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_decal.svg")
@SerialName("hollowengine:vfx/decal")
data class VfxDecalSpec(
    @EditorHidden override val id: String = newVfxNodeId("decal"),
    @EditorHidden override val name: String = "Decal",
    @EditorHidden override val enabled: Boolean = true,
    @EditorHidden override val transform: VfxTransform = VfxTransform.IDENTITY,
    @EditorHidden override val children: List<VfxNodeSpec> = emptyList(),
    val decal: Decal = Decal(),
    val opacity: VfxValue = VfxValue.ONE,
    val tint: VfxColorValue = VfxColorValue.WHITE,
    override val particle: VfxAppearance = VfxAppearance(size = VfxVec3Value.all(1f)),
) : VfxNodeSpec(), VfxParticleRendererSpec {
    override fun withCommon(
        id: String,
        name: String,
        enabled: Boolean,
        transform: VfxTransform,
        children: List<VfxNodeSpec>,
    ) = copy(id = id, name = name, enabled = enabled, transform = transform, children = children)

    override fun withParticle(particle: VfxAppearance) = copy(particle = particle)

    override fun expressions(): List<String> = opacity.sources() + tint.sources() + particle.expressions()

    override fun animatables(): List<VfxAnimatable> = listOf(
        scalar(VfxProperty.DECAL_OPACITY, "decal_opacity", opacity),
        color(VfxProperty.TINT, "tint", tint),
    ) + particle.animatables()
}
