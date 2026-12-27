
package ru.hollowhorizon.hollowengine.common.vfx

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.animation.AnimCurve
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.MaterialBlend
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshGeometry
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.edited
import ru.hollowhorizon.hollowengine.common.scene.nodeRef
import ru.hollowhorizon.hollowengine.common.scene.refAddress
import ru.hollowhorizon.hollowengine.common.utils.ColorGradient
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

/** A node drawn with a material. */
abstract class VfxSurfaceSpec : VfxNodeSpec() {
    abstract var material: VfxMaterialSpec

    /**
     * Multiplied into the color the surface already has, a particle's own included. A trail and a
     * beam read it along their length, so a gradient on the lifetime fades them from head to tail.
     */
    abstract var tint: VfxColorValue

    fun withSurface(
        material: VfxMaterialSpec = this.material,
        tint: VfxColorValue = this.tint,
    ): VfxSurfaceSpec = edited {
        this.material = material
        this.tint = tint
    }

    override fun expressions(): List<String> = tint.sources() + material.expressions()
}

/** How a plane is turned towards the viewer. */
@Serializable
enum class VfxFacing {
    /** Keeps its rotation, so the plane sits in the world like a decal. */
    NONE,

    /** Always flat to the camera; the authored Z rotation still spins it. */
    CAMERA,

    /** Flat to the camera but locked to [VfxPlaneSpec.facingAxis]: smoke columns, beams, etc. */
    CAMERA_AXIS,

    /** Flat to the camera and stretched along the way the particle travels: sparks, rain. */
    VELOCITY,
}

/** One textured quad, a unit square before its size or scale. */
@Registerable
@Syncable
@EditorName("hollowengine.gui.vfx.node_plane")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_plane.svg")
@SerialName("hollowengine:vfx/plane")
@EditorCategory("hollowengine.gui.component_categories.shapes")
class VfxPlaneSpec(
    override var material: VfxMaterialSpec = VfxMaterialSpec(),
    override var tint: VfxColorValue = VfxColorValue.WHITE,
    var facing: VfxFacing = VfxFacing.CAMERA,
    var facingAxis: Vec3f = Vec3f.Y_AXIS,
    override var particle: VfxAppearance = VfxAppearance(),
) : VfxSurfaceSpec(), VfxParticleRendererSpec {
    override fun expressions() = super.expressions() + particle.expressions()
}

/** A built-in mesh, one block across before its size or scale, with normals and texture coordinates. */
abstract class VfxMeshSpec : VfxSurfaceSpec(), VfxParticleRendererSpec {
    /** Turns the mesh along the way the particle travels, on top of its own rotation. */
    abstract var alignToVelocity: Boolean

    abstract val geometry: MeshGeometry

    override fun expressions() = super.expressions() + particle.expressions()
}

@Registerable
@Syncable
@EditorName("hollowengine.gui.vfx.node_cube")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_cube.svg")
@SerialName("hollowengine:vfx/cube")
@EditorCategory("hollowengine.gui.component_categories.shapes")
class VfxCubeSpec(
    override var material: VfxMaterialSpec = VfxMaterialSpec(texture = WHITE_TEXTURE),
    override var tint: VfxColorValue = VfxColorValue.WHITE,
    override var alignToVelocity: Boolean = false,
    override var particle: VfxAppearance = VfxAppearance(),
) : VfxMeshSpec() {
    override val geometry get() = MeshGeometry.of(BuiltInMeshIds.CUBE)
}

@Registerable
@Syncable
@EditorName("hollowengine.gui.vfx.node_sphere")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_sphere.svg")
@SerialName("hollowengine:vfx/sphere")
@EditorCategory("hollowengine.gui.component_categories.shapes")
class VfxSphereSpec(
    override var material: VfxMaterialSpec = VfxMaterialSpec(texture = WHITE_TEXTURE),
    override var tint: VfxColorValue = VfxColorValue.WHITE,
    override var alignToVelocity: Boolean = false,
    /** Slices around the vertical axis; half as many rings go from pole to pole. */
    var segments: Int = 24,
    override var particle: VfxAppearance = VfxAppearance(),
) : VfxMeshSpec() {
    override val geometry get() = MeshGeometry.of(BuiltInMeshIds.SPHERE, segments)
}

@Registerable
@Syncable
@EditorName("hollowengine.gui.vfx.node_cylinder")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_cylinder.svg")
@SerialName("hollowengine:vfx/cylinder")
@EditorCategory("hollowengine.gui.component_categories.shapes")
class VfxCylinderSpec(
    override var material: VfxMaterialSpec = VfxMaterialSpec(texture = WHITE_TEXTURE),
    override var tint: VfxColorValue = VfxColorValue.WHITE,
    override var alignToVelocity: Boolean = false,
    var segments: Int = 24,
    /** Whether the ends are closed; an open tube is what shockwaves and portals are made of. */
    var caps: Boolean = true,
    override var particle: VfxAppearance = VfxAppearance(),
) : VfxMeshSpec() {
    override val geometry get() = MeshGeometry.of(BuiltInMeshIds.CYLINDER, segments, caps)
}

/** A model in its bind pose, drawn through the model renderer with its own materials. */
@Registerable
@Syncable
@EditorName("hollowengine.gui.vfx.node_model")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_model.svg")
@SerialName("hollowengine:vfx/model")
@EditorCategory("hollowengine.gui.component_categories.shapes")
class VfxModelSpec(
    var model: String = "",
    /** Turns the model along the way the particle travels, on top of its own rotation. */
    var alignToVelocity: Boolean = false,
    var emissive: Boolean = false,
    override var particle: VfxAppearance = VfxAppearance(),
) : VfxNodeSpec(), VfxParticleRendererSpec {
    override fun expressions() = particle.expressions()
}

/** How a ribbon lays its texture along its length. */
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
@EditorName("hollowengine.gui.vfx.node_trail")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_trail.svg")
@SerialName("hollowengine:vfx/trail")
@EditorCategory("hollowengine.gui.component_categories.effects")
class VfxTrailSpec(
    override var material: VfxMaterialSpec = VfxMaterialSpec(texture = WHITE_TEXTURE, blend = MaterialBlend.ADDITIVE),
    override var tint: VfxColorValue = VfxColorValue.Gradient(ColorGradient.fade()),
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
) : VfxSurfaceSpec(), VfxParticleRendererSpec {
    override fun expressions() = super.expressions() + width.sources() + particle.color.sources()
}

/**
 * A ribbon from the node to another node, or to a point of its own, bent by noise: lasers,
 * lightning, tethers.
 */
@Registerable
@Syncable
@EditorName("hollowengine.gui.vfx.node_beam")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_beam.svg")
@SerialName("hollowengine:vfx/beam")
@EditorCategory("hollowengine.gui.component_categories.effects")
class VfxBeamSpec(
    override var material: VfxMaterialSpec = VfxMaterialSpec(texture = WHITE_TEXTURE, blend = MaterialBlend.ADDITIVE),
    override var tint: VfxColorValue = VfxColorValue.WHITE,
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
) : VfxSurfaceSpec() {
    var target: SceneObject? by nodeRef(target)

    val targetAddress: SceneAddress? get() = refAddress("target")

    override fun expressions() = super.expressions() + width.sources() + noise.sources()
}

/** A plain white texture, for surfaces whose look comes from the tint or a shader. */
const val WHITE_TEXTURE = Mesh.WHITE_TEXTURE
