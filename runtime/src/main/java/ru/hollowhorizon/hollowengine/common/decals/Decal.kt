package ru.hollowhorizon.hollowengine.common.decals

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.util.Mth
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.scene.AllowMultiple
import ru.hollowhorizon.hollowengine.common.scene.Bounded
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.textures.TextureConsumer
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.BoundsBuilder
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.*
import kotlin.math.tan

/** How a decal casts its picture onto what is under it. */
@Serializable
enum class DecalProjection {
    /** Straight down through a box: a picture laid on whatever the box holds, graffiti or a puddle. */
    BOX,

    /** Out of a point, widening with distance as a projector's light does: a slide or a film on a wall. */
    PROJECTOR,
}

/** How a decal mixes with the surface it lies on. */
@Serializable
enum class DecalBlend { NORMAL, ADDITIVE, MULTIPLY }

private const val LANG = "hollowengine.gui.decal"

/** Projects a texture along local -Y, once per node or once per particle under an emitter. */
@SerialName(Decal.TYPE_ID)
@Registerable
@AllowMultiple
@Syncable
@EditorName("hollowengine.gui.rig_editor.kind_decal")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_decal.svg")
@EditorCategory("hollowengine.gui.component_categories.effects")
class Decal(
    @EditorName("$LANG.texture")
    @EditorDescription("$LANG.texture.hint")
    @EditorAsset(".png")
    var texture: TextureSource = TextureSource.Asset(""),
    @EditorName("$LANG.projection")
    @EditorDescription("$LANG.projection.hint")
    var projection: DecalProjection = DecalProjection.BOX,
    @EditorName("$LANG.width")
    @EditorRange(min = 0.01)
    var width: Float = 1f,
    @EditorName("$LANG.length")
    @EditorDescription("$LANG.length.hint")
    @EditorDefault("1.0")
    @EditorRange(min = 0.01)
    var length: Float? = null,
    @EditorName("$LANG.reach")
    @EditorDescription("$LANG.reach.hint")
    @EditorDefault("1.0")
    @EditorRange(min = 0.01)
    var reach: Float? = null,
    @EditorName("$LANG.field_of_view")
    @EditorRange(1.0, 170.0)
    var fieldOfView: Float = 45f,
    @EditorName("$LANG.color")
    @EditorDescription("$LANG.color.hint")
    var color: VfxColorValue = VfxColorValue.WHITE,
    @EditorName("$LANG.opacity")
    var opacity: VfxValue = VfxValue.ONE,
    @EditorName("$LANG.angle_fade")
    @EditorDescription("$LANG.angle_fade.hint")
    @EditorRange(0.0, 90.0)
    var angleFade: Float = 70f,
    @EditorName("$LANG.blend")
    var blend: DecalBlend = DecalBlend.NORMAL,
    @EditorName("$LANG.emissive")
    var emissive: Boolean = false,
    /** Per-particle size, rotation and color. Only used under a VFX emitter. */
    @EditorHidden override var particle: VfxAppearance = VfxAppearance(size = VfxVec3Value.all(1f)),
) : VfxNodeSpec(), VfxParticleRendererSpec, VfxAttachment, Bounded, TextureConsumer {
    override fun textureInputs() = listOf(texture)

    override fun expressions() = opacity.sources() + color.sources() + particle.expressions()

    override fun localBounds(): Bounds3f? {
        if (width <= 0f) return null
        val resolvedLength = (length ?: width).takeIf { it > 0f } ?: return null
        val depth = (reach ?: DEFAULT_BOUNDS_REACH).coerceAtLeast(SURFACE_BOUNDS_TOP * 2f)
        val (halfW, halfL) = when (projection) {
            DecalProjection.BOX -> width * 0.5f to resolvedLength * 0.5f
            DecalProjection.PROJECTOR -> {
                val halfL = depth * tan(fieldOfView.coerceIn(1f, 170f) * 0.5f * Mth.DEG_TO_RAD)
                val halfW = halfL * (width / resolvedLength)
                halfW to halfL
            }
        }
        return Bounds3f(Vec3f(-halfW, -depth, -halfL), Vec3f(halfW, SURFACE_BOUNDS_TOP, halfL))
    }

    override fun includeBounds(owner: SceneObject, builder: BoundsBuilder) {
        if (!owner.isVisible) return
        val local = localBounds() ?: return
        builder.include(local, owner.worldTransform)
    }

    companion object {
        const val TYPE_ID = "hollowengine:rig/decal"
        private const val DEFAULT_BOUNDS_REACH = 32f
        internal const val SURFACE_BOUNDS_TOP = 0.05f
    }
}
