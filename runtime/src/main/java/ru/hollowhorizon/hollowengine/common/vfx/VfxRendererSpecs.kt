
package ru.hollowhorizon.hollowengine.common.vfx

import ru.hollowhorizon.hollowengine.common.textures.TextureConsumer
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.animation.AnimCurve
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.models.MaterialBlend
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.nodeRef
import ru.hollowhorizon.hollowengine.common.scene.refAddress
import ru.hollowhorizon.hollowengine.common.utils.ColorGradient
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

/** The length color is sampled along the strip, from head to tail. */
abstract class VfxRibbonSpec : VfxNodeSpec(), TextureConsumer {
    abstract var material: MaterialSpec
    abstract var options: VfxSurfaceOptions
    abstract var lengthColor: VfxColorValue

    override fun textureInputs() = material.textures.values
    override fun expressions() = lengthColor.sources()
}

/** How a plane is turned towards the viewer. */
@Serializable
enum class VfxFacing {
    /** Keeps its rotation, so the plane sits in the world like a decal. */
    NONE,

    /** Always flat to the camera; the authored Z rotation still spins it. */
    CAMERA,

    /** Flat to the camera but locked to [ParticleAppearance.facingAxis]: smoke columns, beams, etc. */
    CAMERA_AXIS,

    /** Flat to the camera and stretched along the way the particle travels: sparks, rain. */
    VELOCITY,
}

/** Optional particle channels for the subtree rooted here. Geometry and shading belong to Mesh. */
@Registerable
@Syncable
@EditorName(Lang.Hollowengine.Gui.Vfx.PARTICLE_APPEARANCE)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Vfx.NODE_PLANE_ID)
@SerialName("hollowengine:vfx/appearance")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.EFFECTS)
class ParticleAppearance(
    override var particle: VfxAppearance = VfxAppearance(size = VfxVec3Value.all(1f)),
    var facing: VfxFacing = VfxFacing.NONE,
    var facingAxis: Vec3f = Vec3f.Y_AXIS,
    var alignToVelocity: Boolean = false,
    var uv: VfxUvRect = VfxUvRect.FULL,
) : VfxNodeSpec(), VfxAttachment, VfxParticleRendererSpec {
    override fun expressions() = particle.expressions()
}

@Serializable
enum class VfxRibbonUv {
    /** Once over the whole length, whatever it is. */
    STRETCH,

    /** Once every [VfxTrailSpec.tileLength] blocks. */
    TILE,
}

/**
 * A ribbon through the places its head has been: the node itself, or every particle when it sits
 * under an emitter.
 */
@Registerable
@Syncable
@EditorName(Lang.Hollowengine.Gui.Vfx.NODE_TRAIL)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Vfx.NODE_TRAIL_ID)
@SerialName("hollowengine:vfx/trail")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.EFFECTS)
class VfxTrailSpec(
    override var material: MaterialSpec = particleMaterial(texture = WHITE_TEXTURE, blend = MaterialBlend.ADDITIVE),
    override var options: VfxSurfaceOptions = VfxSurfaceOptions(),
    override var lengthColor: VfxColorValue = VfxColorValue.Gradient(ColorGradient.fade()),
    /**
     * Blocks across, read from head (`p.progress` 0) to tail (1). Under an emitter the other
     * particle inputs are the particle's own, and its color multiplies the tint.
     */
    var width: VfxValue = VfxValue.OverTime(AnimCurve.ramp(0.2f, 0f)),
    /** Seconds a point of the trail stays. */
    var lifetime: Float = 0.5f,
    /** How far the head moves before the trail takes a new point. */
    var minDistance: Float = 0.05f,
    var maxPoints: Int = 32,
    var uvMode: VfxRibbonUv = VfxRibbonUv.STRETCH,
    var tileLength: Float = 1f,
    /** Only the color is read: a trail has a width of its own and no turn. */
    override var particle: VfxAppearance = VfxAppearance(),
) : VfxRibbonSpec(), VfxParticleRendererSpec {
    override fun expressions() = super.expressions() + width.sources() + particle.color.sources()
}

/**
 * A ribbon from the node to another node, or to a point of its own, bent by noise: lasers,
 * lightning, tethers.
 */
@Registerable
@Syncable
@EditorName(Lang.Hollowengine.Gui.Vfx.NODE_BEAM)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Vfx.NODE_BEAM_ID)
@SerialName("hollowengine:vfx/beam")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.EFFECTS)
class VfxBeamSpec(
    override var material: MaterialSpec = particleMaterial(texture = WHITE_TEXTURE, blend = MaterialBlend.ADDITIVE),
    override var options: VfxSurfaceOptions = VfxSurfaceOptions(),
    override var lengthColor: VfxColorValue = VfxColorValue.WHITE,
    /** The node the beam ends at; null ends it at [end]. */
    target: SceneAddress? = null,
    /** The end point in the space of this node, when there is no [target]. */
    var end: Vec3f = Vec3f(0f, 2f, 0f),
    /** Blocks across, read from start (`p.progress` 0) to end (1). */
    var width: VfxValue = VfxValue.Const(0.15f),
    var segments: Int = 24,
    /** How far, in blocks, noise pushes the middle of the beam aside; the ends stay put. */
    var noise: VfxValue = VfxValue.ZERO,
    /** Noise waves per block of beam. */
    var noiseFrequency: Float = 1.5f,
    /** How fast the noise changes, in cycles per second. */
    var noiseSpeed: Float = 4f,
    /** Texture lengths per second the texture slides from start to end. */
    var uvScroll: Float = 0f,
    var uvMode: VfxRibbonUv = VfxRibbonUv.STRETCH,
    var tileLength: Float = 1f,
) : VfxRibbonSpec() {
    var target: SceneObject? by nodeRef(target)

    val targetAddress: SceneAddress? get() = refAddress("target")

    override fun expressions() = super.expressions() + width.sources() + noise.sources()
}

/** A plain white texture, for surfaces whose look comes from the tint or a shader. */
const val WHITE_TEXTURE = Mesh.WHITE_TEXTURE
