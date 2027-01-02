package ru.hollowhorizon.hollowengine.common.decals

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.animation.ClipTimed
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.models.textureInputs
import ru.hollowhorizon.hollowengine.common.scene.AllowMultiple
import ru.hollowhorizon.hollowengine.common.scene.Bounded
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.textures.TextureConsumer
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.BoundsBuilder
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.*
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang


/** Projects a material along local -Y, once per node or once per particle under an emitter. */
@SerialName(Decal.TYPE_ID)
@Registerable
@AllowMultiple
@Syncable
@EditorName(Lang.Hollowengine.Gui.RigEditor.KIND_DECAL)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Vfx.NODE_DECAL_ID)
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.EFFECTS)
class Decal(
    @EditorName(Lang.Hollowengine.Gui.MaterialRef.MATERIAL)
    var material: MaterialRef = MaterialRef.Inline(),
    @EditorName(Lang.Hollowengine.Gui.Decal.WIDTH)
    @EditorRange(min = 0.01)
    var width: Float = 1f,
    @EditorName(Lang.Hollowengine.Gui.Decal.LENGTH)
    @EditorDescription(Lang.Hollowengine.Gui.Decal.Length.HINT)
    @EditorDefault("1.0")
    @EditorRange(min = 0.01)
    var length: Float? = null,
    @EditorName(Lang.Hollowengine.Gui.Decal.REACH)
    @EditorDescription(Lang.Hollowengine.Gui.Decal.Reach.HINT)
    @EditorDefault("1.0")
    @EditorRange(min = 0.01)
    var reach: Float? = null,
    @EditorName(Lang.Hollowengine.Gui.Decal.PRIORITY)
    @EditorDescription(Lang.Hollowengine.Gui.Decal.Priority.HINT)
    var priority: Int = 0,
    @EditorName(Lang.Hollowengine.Gui.Decal.ANGLE_LIMIT)
    @EditorDescription(Lang.Hollowengine.Gui.Decal.AngleLimit.HINT)
    @EditorDefault("90.0")
    @EditorRange(0.0, 180.0)
    var angleLimit: Float? = null,
    /** Per-particle size, rotation and color. Only used under a VFX emitter. */
    @EditorHidden override var particle: VfxAppearance = VfxAppearance(size = VfxVec3Value.all(1f)),
) : VfxNodeSpec(), VfxParticleRendererSpec, VfxAttachment, Bounded, TextureConsumer, ClipTimed {
    override fun textureInputs() = material.textureInputs()

    override fun expressions() = particle.expressions()

    internal val hasMaterial: Boolean
        get() = material !== MaterialRef.Default && material != EMPTY_MATERIAL

    override fun localBounds(): Bounds3f? {
        val halfW = width * 0.5f
        val halfL = (length ?: width) * 0.5f
        val depth = reach ?: DEFAULT_BOUNDS_REACH
        if (!halfW.isFinite() || !halfL.isFinite() || !depth.isFinite() || halfW <= 0f || halfL <= 0f || depth <= 0f) return null
        return Bounds3f(Vec3f(-halfW, -depth, -halfL), Vec3f(halfW, SURFACE_BOUNDS_TOP, halfL))
    }

    override fun includeBounds(owner: SceneObject, builder: BoundsBuilder) {
        if (!owner.isVisible) return
        val local = localBounds() ?: return
        builder.include(local, owner.worldTransform)
    }

    companion object {
        const val TYPE_ID = "hollowengine:rig/decal"
        private val EMPTY_MATERIAL = MaterialRef.Inline(MaterialSpec())
        private const val DEFAULT_BOUNDS_REACH = 32f
        internal const val SURFACE_BOUNDS_TOP = 0.05f
    }
}
