package ru.hollowhorizon.hollowengine.common.vfx

import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.AllowsChildren
import ru.hollowhorizon.hollowengine.common.scene.LightSource
import ru.hollowhorizon.hollowengine.common.scene.TemplateChildrenOwner
import ru.hollowhorizon.hollowengine.common.scene.SharedTemplateComponent
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.modules.VfxModuleSpec
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

/** Where an emitter keeps the positions and velocities of its particles. */
@Serializable
enum class VfxSimulationSpace {
    /** Particles follow the emitter after birth. */
    LOCAL,

    /** Particles move independently of the emitter after birth. */
    WORLD,
}

/** How many particles appear and when the emitter stops. */
@Serializable
@SchemaType
data class VfxEmission(
    /** Particles per second. */
    val rate: VfxValue = VfxValue.Const(20f),
    /** Particles released at once when a loop starts. */
    val burst: Int = 0,
    /** Seconds the emitter stays active; zero means forever. */
    val duration: Float = 2f,
    val loop: Boolean = true,
    /** Seconds of silence between loops. */
    val loopDelay: Float = 0f,
    val maxParticles: Int = 256,
)

/** Shapes a particle can be born on. */
@Serializable
enum class VfxShapeKind {
    POINT, SPHERE, BOX, CONE, DISC, LINE,

    /** The surface of a model in its bind pose. */
    MODEL,
}

/** Which way a newborn particle is sent. */
@Serializable
enum class VfxDirectionMode {
    /** Outwards from the shape. Away from a sphere center, along a cone, up from a disc, off a model surface. */
    SHAPE,

    /** A random direction, whatever the shape. */
    RANDOM,

    /** Always [VfxShape.direction]. */
    FIXED,
}

/**
 * Where particles are born.
 */
@Serializable
@SchemaType
data class VfxShape(
    val kind: VfxShapeKind = VfxShapeKind.POINT,
    val radius: VfxValue = VfxValue.Const(0.5f),
    /** Box half-extents, and the end point of a line. */
    val extents: VfxVec3Value = VfxVec3Value.all(0.5f),
    /** Cone half-angle in degrees. */
    val angle: VfxValue = VfxValue.Const(25f),
    /** 0 puts particles on the surface only, 1 fills the whole volume. */
    val thickness: VfxValue = VfxValue.ONE,
    val direction: Vec3f = Vec3f.Y_AXIS,
    val directionMode: VfxDirectionMode = VfxDirectionMode.SHAPE,
    /** The model whose surface a [VfxShapeKind.MODEL] shape covers. */
    val model: String = "",
) {
    fun expressions(): List<String> = radius.sources() + extents.sources() + angle.sources() + thickness.sources()
}

/**
 * What a particle is given at spawn and never changes afterward.
 */
@Serializable
@SchemaType
data class VfxSpawn(
    /** Seconds the particle lives. */
    val lifetime: VfxValue = VfxValue.Const(1f),
    /** Blocks per second along the shape direction. */
    val speed: VfxValue = VfxValue.Const(1f),
    /** An extra offset from the point the shape picked. */
    val offset: VfxVec3Value = VfxVec3Value.ZERO,
    /** How much of the emitter own velocity the particle keeps, 0 to 1. */
    val inheritVelocity: VfxValue = VfxValue.ZERO,
) {
    fun expressions(): List<String> =
        lifetime.sources() + speed.sources() + offset.sources() + inheritVelocity.sources()
}

/**
 * The forces every emitter has, as opposed to the ones that come from modules.
 */
@Serializable
@SchemaType
data class VfxMotion(
    /** Blocks per second squared, pulling down. */
    val gravity: VfxValue = VfxValue.ZERO,
    /** Fraction of speed lost per second, 0 to 1. */
    val drag: VfxValue = VfxValue.ZERO,
) {
    fun expressions(): List<String> = gravity.sources() + drag.sources()
}

/** What happens to a particle that a sub-emitter reacts to. */
@Serializable
enum class VfxParticleEvent {
    SPAWN,

    /** Of age, or of a collision that kills it. */
    DEATH,

    /** Touching a block. */
    COLLISION,

    /** All the while it lives; the count is then per second. */
    ALIVE,
}

@Serializable
@SchemaType
data class VfxSubEmission(
    val event: VfxParticleEvent = VfxParticleEvent.DEATH,
    val count: VfxValue = VfxValue.Const(12f),
    val inheritVelocity: VfxValue = VfxValue.ZERO,
) {
    fun expressions(): List<String> = count.sources() + inheritVelocity.sources()
}

/**
 * Makes particles and moves them. It draws nothing itself: the renderers directly under it do, one
 * each per particle.
 */
@Registerable
@Syncable
@EditorName(Lang.Hollowengine.Gui.Vfx.NODE_EMITTER)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Vfx.NODE_EMITTER_ID)
@SerialName("hollowengine:vfx/emitter")
@AllowsChildren(VfxNodeSpec::class, Mesh::class, LightSource::class, SharedTemplateComponent::class)
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.EFFECTS)
class VfxEmitterSpec(
    var emission: VfxEmission = VfxEmission(),
    var space: VfxSimulationSpace = VfxSimulationSpace.WORLD,
    /** In world space, inherit the parent's rotation at birth. In local space, follow rotation after birth. */
    var inheritRotation: Boolean = true,
    var inheritScale: Boolean = false,
    var shape: VfxShape = VfxShape(),
    var spawn: VfxSpawn = VfxSpawn(),
    var motion: VfxMotion = VfxMotion(),
    var modules: List<VfxModuleSpec> = emptyList(),
    var subEmission: VfxSubEmission? = null,
    /** The longest step the simulation may take for this emitter, in seconds. */
    var maxStep: Float = DEFAULT_MAX_STEP,
) : VfxNodeSpec(), TemplateChildrenOwner {
    override fun expressions(): List<String> = buildList {
        addAll(emission.rate.sources())
        addAll(shape.expressions())
        addAll(spawn.expressions())
        addAll(motion.expressions())
        modules.forEach { addAll(it.expressions()) }
        subEmission?.let { addAll(it.expressions()) }
    }
}

internal const val DEFAULT_MAX_STEP = 1f / 60f
