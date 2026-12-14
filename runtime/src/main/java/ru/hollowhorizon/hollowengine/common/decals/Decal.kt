package ru.hollowhorizon.hollowengine.common.decals

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.util.Mth
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.decals.ClientDecal
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.AllowMultiple
import ru.hollowhorizon.hollowengine.common.scene.Bounded
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.Runtime
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.BoundsBuilder
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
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

/** Shared read-only contract for both standalone [Decal] components and embedded [DecalData] values. */
interface DecalSurface: Bounded {
    val texture: String
    val projection: DecalProjection
    val width: Float
    val length: Float?
    val reach: Float?
    val fieldOfView: Float
    val color: Vec3f
    val opacity: Float
    val angleFade: Float
    val blend: DecalBlend
    val emissive: Boolean

    val isVideo: Boolean get() = Decal.VideoExtensions.any { texture.endsWith(it, ignoreCase = true) }

    override fun localBounds(): Bounds3f? {
        if (width <= 0f) return null
        val resolvedLength = (length ?: width).takeIf { it > 0f } ?: return null
        val depth = (reach ?: Decal.DEFAULT_BOUNDS_REACH).coerceAtLeast(Decal.SURFACE_BOUNDS_TOP * 2f)
        val (halfW, halfL) = when (projection) {
            DecalProjection.BOX -> width * 0.5f to resolvedLength * 0.5f
            DecalProjection.PROJECTOR -> {
                val halfL = depth * tan(fieldOfView.coerceIn(1f, 170f) * 0.5f * Mth.DEG_TO_RAD)
                val halfW = halfL * (width / resolvedLength)
                halfW to halfL
            }
        }
        return Bounds3f(Vec3f(-halfW, -depth, -halfL), Vec3f(halfW, Decal.SURFACE_BOUNDS_TOP, halfL))
    }
}

/** Serializable value payload used when embedding decal settings inside another component such as VFX. */
@Serializable
@SchemaType
data class DecalData(
    @EditorName("$LANG.texture")
    @EditorDescription("$LANG.texture.hint")
    @EditorAsset(".png", ".mp4", ".webm", ".mkv", ".mov", ".avi")
    override val texture: String = "",
    @EditorName("$LANG.projection")
    @EditorDescription("$LANG.projection.hint")
    override val projection: DecalProjection = DecalProjection.BOX,
    @EditorName("$LANG.width")
    @EditorRange(min = 0.01)
    override val width: Float = 1f,
    @EditorName("$LANG.length")
    @EditorDescription("$LANG.length.hint")
    @EditorDefault("1.0")
    @EditorRange(min = 0.01)
    override val length: Float? = null,
    @EditorName("$LANG.reach")
    @EditorDescription("$LANG.reach.hint")
    @EditorDefault("1.0")
    @EditorRange(min = 0.01)
    override val reach: Float? = null,
    @EditorName("$LANG.field_of_view")
    @EditorRange(1.0, 170.0)
    override val fieldOfView: Float = 45f,
    @EditorName("$LANG.color")
    @EditorDescription("$LANG.color.hint")
    override val color: Vec3f = Vec3f.ONES,
    @EditorName("$LANG.opacity")
    @EditorRange(0.0, 1.0, slider = true)
    override val opacity: Float = 1f,
    @EditorName("$LANG.angle_fade")
    @EditorDescription("$LANG.angle_fade.hint")
    @EditorRange(0.0, 90.0)
    override val angleFade: Float = 70f,
    @EditorName("$LANG.blend")
    override val blend: DecalBlend = DecalBlend.NORMAL,
    @EditorName("$LANG.emissive")
    override val emissive: Boolean = false,
) : DecalSurface

/**
 * A picture projected onto the surfaces in front of it, along its own down axis: the box or the cone of a
 * projector says what it reaches, and everything in there wears the picture, whatever it is.
 */
@SerialName(Decal.TYPE_ID)
@Registerable
@AllowMultiple
@Syncable
@Runtime(ClientDecal::class, LogicalSide.CLIENT)
@EditorName("hollowengine.gui.rig_editor.kind_decal")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_decal.svg")
open class Decal(
    @EditorName("$LANG.texture")
    @EditorDescription("$LANG.texture.hint")
    @EditorAsset(".png", ".mp4", ".webm", ".mkv", ".mov", ".avi")
    override var texture: String = "",
    @EditorName("$LANG.projection")
    @EditorDescription("$LANG.projection.hint")
    override var projection: DecalProjection = DecalProjection.BOX,
    @EditorName("$LANG.width")
    @EditorRange(min = 0.01)
    override var width: Float = 1f,
    @EditorName("$LANG.length")
    @EditorDescription("$LANG.length.hint")
    @EditorDefault("1.0")
    @EditorRange(min = 0.01)
    override var length: Float? = null,
    @EditorName("$LANG.reach")
    @EditorDescription("$LANG.reach.hint")
    @EditorDefault("1.0")
    @EditorRange(min = 0.01)
    override var reach: Float? = null,
    @EditorName("$LANG.field_of_view")
    @EditorRange(1.0, 170.0)
    override var fieldOfView: Float = 45f,
    @EditorName("$LANG.color")
    @EditorDescription("$LANG.color.hint")
    override var color: Vec3f = Vec3f.ONES,
    @EditorName("$LANG.opacity")
    @EditorRange(0.0, 1.0, slider = true)
    override var opacity: Float = 1f,
    @EditorName("$LANG.angle_fade")
    @EditorDescription("$LANG.angle_fade.hint")
    @EditorRange(0.0, 90.0)
    override var angleFade: Float = 70f,
    @EditorName("$LANG.blend")
    override var blend: DecalBlend = DecalBlend.NORMAL,
    @EditorName("$LANG.emissive")
    override var emissive: Boolean = false,
) : Component(), DecalSurface {

    override fun includeBounds(owner: SceneObject, builder: BoundsBuilder) {
        if (!owner.isVisible) return
        val local = localBounds() ?: return
        builder.include(local, owner.worldTransform)
    }

    companion object {
        const val TYPE_ID = "hollowengine:rig/decal"
        internal const val DEFAULT_BOUNDS_REACH = 32f
        internal const val SURFACE_BOUNDS_TOP = 0.05f
        val VideoExtensions = listOf(".mp4", ".webm", ".mkv", ".mov", ".avi")
    }
}
