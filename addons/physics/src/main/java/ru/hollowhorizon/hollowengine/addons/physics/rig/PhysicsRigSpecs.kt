package ru.hollowhorizon.hollowengine.addons.physics.rig

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.addons.physics.generated.Lang
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.colliders.Collider
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import kotlin.math.abs
import ru.hollowhorizon.hollowengine.generated.Assets as CoreAssets
import ru.hollowhorizon.hollowengine.generated.Lang as CoreLang


@Serializable
@SchemaType
data class RigVector(val x: Float = 0f, val y: Float = 0f, val z: Float = 0f) {
    fun toVec3f(): Vec3f = Vec3f(x, y, z)

    companion object {
        val ZERO = RigVector()

        fun of(vector: Vec3f) = RigVector(vector.x, vector.y, vector.z)
    }
}

/**
 * How a body gets on with the other bodies of the same rig.
 */
@Serializable
@SchemaType
data class BodyCollision(
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Physics.Collision.WITH_RIG)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Physics.Collision.WithRig.HINT)
    val withRig: Boolean = true,
    @EditorBone @EditorName(Lang.Hollowengine.Gui.RigEditor.Physics.Collision.IGNORES)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Physics.Collision.Ignores.HINT)
    val ignores: Set<String> = emptySet(),
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Physics.Collision.PUSHES_OUT)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Physics.Collision.PushesOut.HINT)
    val pushesOut: Boolean = false,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Physics.Collision.PUSH)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Physics.Collision.Push.HINT)
    val push: Float = 1f,
) {
    val isSolid: Boolean get() = push >= 1f
}

/**
 * Physics body on a bone.
 */
@Registerable
@Syncable
@SerialName(RigidBody.TYPE_ID)
@EditorCategory(CoreLang.Hollowengine.Gui.ComponentCategories.PHYSICS)
@EditorIcon(CoreAssets.Hollowengine.Textures.Gui.Icons.BOX_ID)
@RequiresExtension(SceneWorldSpace::class)
class RigidBody(
    @EditorWidget(EditorWidgets.COLLIDERS)
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Physics.Body.COLLIDERS)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Physics.Body.Colliders.HINT)
    var colliders: List<String> = emptyList(),
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Physics.Body.DENSITY)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Physics.Body.Density.HINT)
    var density: Float = 1050f,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Physics.Body.LINEAR_DAMPING)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Physics.Body.LinearDamping.HINT)
    var linearDamping: Float = 0.05f,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Physics.Body.ANGULAR_DAMPING)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Physics.Body.AngularDamping.HINT)
    var angularDamping: Float = 0.15f,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Physics.Body.GRAVITY)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Physics.Body.Gravity.HINT)
    var gravityFactor: Float = 1f,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Physics.Body.FRICTION)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Physics.Body.Friction.HINT)
    var friction: Float = 0.6f,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Physics.Body.RESTITUTION)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Physics.Body.Restitution.HINT)
    var restitution: Float = 0f,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Physics.Body.COLLISION)
    var collision: BodyCollision = BodyCollision(),
) : Component() {
    /** The colliders of [bone] this body is made of: those it names, or every one when it names none. */
    fun partsOn(bone: List<Any>): List<Collider> =
        bone.filterIsInstance<Collider>().filter { colliders.isEmpty() || it.id in colliders }

    companion object {
        const val TYPE_ID = "hollowengine:physics/rigid_body"
    }
}

/**
 * How far a bone may turn around one of its own axes, in degrees.
 */
@Serializable
@SchemaType
data class AxisLimit(
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Physics.Axis.MIN) @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Physics.Axis.Min.HINT) val min: Float = 0f,

    @EditorName(Lang.Hollowengine.Gui.RigEditor.Physics.Axis.MAX) @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Physics.Axis.Max.HINT) val max: Float = 0f,
) {
    val isLocked: Boolean get() = max - min < MIN_RANGE

    /** How far either way the axis reaches; what a joint that has to be symmetric is given. */
    val reach: Float get() = maxOf(abs(min), abs(max))

    companion object {
        val LOCKED = AxisLimit()

        fun of(reach: Float) = AxisLimit(-reach, reach)

        const val MIN_RANGE = 0.5f
    }
}

/**
 * How far a joint lets a bone turn, one axis at a time.
 */
@Serializable
@SchemaType
data class JointLimits(
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Physics.Limits.X)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Physics.Limits.XGroup.HINT)
    val x: AxisLimit = AxisLimit(-30f, 30f),
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Physics.Limits.Y)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Physics.Limits.YGroup.HINT)
    val y: AxisLimit = AxisLimit(-55f, 55f),
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Physics.Limits.Z)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Physics.Limits.ZGroup.HINT)
    val z: AxisLimit = AxisLimit(-55f, 55f),
) {
    val axes: List<AxisLimit> get() = listOf(x, y, z)

    /** The one axis left open, or null when the joint is welded or bends more than one way. */
    val hingeAxis: Int?
        get() = axes.indexOfFirst { !it.isLocked }.takeIf { it >= 0 && axes.count { a -> !a.isLocked } == 1 }

    val isFixed: Boolean get() = axes.all(AxisLimit::isLocked)

    companion object {
        val FIXED = JointLimits(AxisLimit.LOCKED, AxisLimit.LOCKED, AxisLimit.LOCKED)

        fun hinge(min: Float, max: Float) = JointLimits(AxisLimit(min, max), AxisLimit.LOCKED, AxisLimit.LOCKED)
    }
}

/**
 * What holds a bone's body to another one. Physical skeleton, which is not always the model's.
 */
@Registerable
@Syncable
@RequiresComponent(RigidBody::class)
@SerialName(Joint.TYPE_ID)
@EditorCategory(CoreLang.Hollowengine.Gui.ComponentCategories.PHYSICS)
@EditorIcon(CoreAssets.Hollowengine.Textures.Gui.Icons.LINK_ID)
@RequiresExtension(SceneWorldSpace::class)
class Joint(
    parent: SceneObject? = null,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Physics.Joint.LIMITS)
    var limits: JointLimits = JointLimits(),
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Physics.Joint.PIVOT)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Physics.Joint.Pivot.HINT)
    var pivot: RigVector = RigVector.ZERO,
) : Component() {
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Physics.Joint.PARENT)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Physics.Joint.Parent.HINT)
    var parent: SceneObject? by nodeRef()

    init {
        this.parent = parent
    }

    companion object {
        const val TYPE_ID = "hollowengine:physics/joint"
    }
}
