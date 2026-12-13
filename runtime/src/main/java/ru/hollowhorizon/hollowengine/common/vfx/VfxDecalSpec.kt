package ru.hollowhorizon.hollowengine.common.vfx

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.decals.DecalData

/**
 * A decal the effect casts down its node: once in its own place, or on every particle of its emitter it sits right
 * under, sized, turned and colored as the particle is, as blood splashes or footprints are.
 *
 * [opacity] and [tint] multiply those of [decal], and are the place for expressions and timeline tracks.
 */
@Registerable
@Syncable
@EditorName("hollowengine.gui.vfx.node_decal")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_decal.svg")
@SerialName("hollowengine:vfx/decal")
class VfxDecalSpec(
    var decal: DecalData = DecalData(),
    var opacity: VfxValue = VfxValue.ONE,
    var tint: VfxColorValue = VfxColorValue.WHITE,
    override var particle: VfxAppearance = VfxAppearance(size = VfxVec3Value.all(1f)),
) : VfxNodeSpec(), VfxParticleRendererSpec {
    override fun expressions(): List<String> = opacity.sources() + tint.sources() + particle.expressions()
}
