package ru.hollowhorizon.hollowengine.common.decals

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.util.Mth
import org.joml.Matrix4f
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.decals.DecalDraw
import ru.hollowhorizon.hollowengine.client.decals.decals
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.scene.Bounded
import ru.hollowhorizon.hollowengine.common.scene.Renderable
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scripting.annotations.Attach
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.BoundsBuilder
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.UUID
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

/**
 * A picture projected onto the surfaces in front of it, along its own down axis: the box or the cone of a
 * projector says what it reaches, and everything in there wears the picture, whatever it is.
 */
@Serializable
@SerialName(Decal.TYPE_ID)
@Registerable
@Syncable
@Attach(SceneObject::class)
@EditorName("hollowengine.gui.rig_editor.kind_decal")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_decal.svg")
data class Decal(
    /** A texture, or a video when the Media addon can play one. */
    @EditorName("$LANG.texture")
    @EditorDescription("$LANG.texture.hint")
    @EditorAsset(".png", ".mp4", ".webm", ".mkv", ".mov", ".avi")
    val texture: String = "",
    @EditorName("$LANG.projection")
    @EditorDescription("$LANG.projection.hint")
    val projection: DecalProjection = DecalProjection.BOX,
    /** Across the picture, in blocks; a projector reads width over length as the shape of its picture. */
    @EditorName("$LANG.width")
    @EditorRange(min = 0.01)
    val width: Float = 1f,
    /** Along the picture, in blocks; null keeps the proportions of the picture. */
    @EditorName("$LANG.length")
    @EditorDescription("$LANG.length.hint")
    @EditorDefault("1.0")
    @EditorRange(min = 0.01)
    val length: Float? = null,
    /** How far down from its place the decal reaches, in blocks, a projector included; null reaches the surface below. */
    @EditorName("$LANG.reach")
    @EditorDescription("$LANG.reach.hint")
    @EditorDefault("1.0")
    @EditorRange(min = 0.01)
    val reach: Float? = null,
    /** How wide a projector opens along the length of the picture, in degrees. */
    @EditorName("$LANG.field_of_view")
    @EditorRange(1.0, 170.0)
    val fieldOfView: Float = 45f,
    @EditorName("$LANG.color")
    @EditorDescription("$LANG.color.hint")
    val color: Vec3f = Vec3f.ONES,
    @EditorName("$LANG.opacity")
    @EditorRange(0.0, 1.0, slider = true)
    val opacity: Float = 1f,
    /** How far a surface may turn from facing the decal, in degrees, before the picture fades off it. */
    @EditorName("$LANG.angle_fade")
    @EditorDescription("$LANG.angle_fade.hint")
    @EditorRange(0.0, 90.0)
    val angleFade: Float = 70f,
    @EditorName("$LANG.blend")
    val blend: DecalBlend = DecalBlend.NORMAL,
    /** Whether the picture shines on its own rather than being lit by the world where it lies. */
    @EditorName("$LANG.emissive")
    val emissive: Boolean = false,
    @EditorHidden
    val id: String = "decal",
) : Renderable, Bounded {
    val isVideo: Boolean get() = VideoExtensions.any { texture.endsWith(it, ignoreCase = true) }

    override fun includeBounds(owner: SceneObject, builder: BoundsBuilder) {
        if (!owner.modelVisible) return
        val local = localBounds() ?: return
        builder.include(local, owner.worldTransform)
    }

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

    override fun collect(owner: SceneObject, id: UUID, frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        if (!owner.modelVisible) return
        val placement = owner.worldTransform.copyTo(Matrix4f()).mulLocal(sceneToView)
        val key = if (frame.isPreview) {
            val bone = if (owner.modelSource != null) owner.poseName else ""
            "$bone/${this.id}"
        } else null
        frame.decals().add(DecalDraw(this, placement, light, key = key))
    }

    companion object {
        const val TYPE_ID = "hollowengine:rig/decal"
        private const val DEFAULT_BOUNDS_REACH = 32f
        private const val SURFACE_BOUNDS_TOP = 0.05f
        val VideoExtensions = listOf(".mp4", ".webm", ".mkv", ".mov", ".avi")
    }
}

@Deprecated("Use Decal")
typealias DecalSpec = Decal
