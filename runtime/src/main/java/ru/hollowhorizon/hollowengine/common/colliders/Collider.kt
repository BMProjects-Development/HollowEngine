package ru.hollowhorizon.hollowengine.common.colliders

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorDescription
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorRange
import ru.hollowhorizon.hollowengine.common.scene.AllowMultiple
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.RequiresExtension
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace
import ru.hollowhorizon.hollowengine.common.utils.math.*
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang


/** How a collider turns. */
@Serializable
enum class ColliderAlignment {
    /** Turns with its bone and with the entity: an oriented box. */
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.Alignment.ORIENTED)
    ORIENTED,

    /** Stays square to the world, only its center follows the bone: an axis-aligned box. */
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.Alignment.WORLD)
    WORLD,
}

/** What a collider takes part in. */
@Serializable
@SchemaType
data class ColliderModes(
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.Modes.HIT)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Collider.Modes.Hit.HINT)
    val hit: Boolean = true,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.Modes.INTERACT)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Collider.Modes.Interact.HINT)
    val interact: Boolean = false,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.Modes.CONTACT)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Collider.Modes.Contact.HINT)
    val contact: ColliderContact = ColliderContact.NONE,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.Modes.FORCE)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Collider.Modes.Force.HINT)
    @EditorRange(min = 0.0)
    val force: Float = 1f,
) {
    /** Whether the crosshair stops at this collider. */
    val isTarget: Boolean get() = hit || interact

    val pushes: Boolean get() = contact == ColliderContact.PUSH
    val solid: Boolean get() = contact == ColliderContact.SOLID

    /** Whether it acts on bodies at all, which is what makes the entity's pose run every tick on a client too. */
    val isPhysical: Boolean get() = contact != ColliderContact.NONE
}

/** What a collider does to an entity that walks into it. */
@Serializable
enum class ColliderContact {
    /** Nothing: it is walked through. */
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.Contact.NONE)
    NONE,

    /** Shoves it aside, the way mobs shove each other. */
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.Contact.PUSH)
    PUSH,

    /** Stops it, and can be stood on; moving, it carries what stands on it. */
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.Contact.SOLID)
    SOLID,
}

/**
 * A box on a bone, or on the model when it hangs on no bone.
 */
@Registerable
@AllowMultiple
@Syncable
@SerialName(Collider.TYPE_ID)
@EditorName(Lang.Hollowengine.Gui.RigEditor.KIND_COLLIDER)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Rig.COLLIDERS_ID)
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.PHYSICS)
@RequiresExtension(SceneWorldSpace::class)
class Collider(
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.NAME)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Collider.Name.HINT)
    var id: String = "collider",
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.ALIGNMENT)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Collider.Alignment.HINT)
    var alignment: ColliderAlignment = ColliderAlignment.ORIENTED,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.OFFSET)
    var offset: Vec3f = Vec3f.ZERO,
    /** Euler degrees, applied X, then Y, then Z. */
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.ROTATION)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Collider.Rotation.HINT)
    var rotation: Vec3f = Vec3f.ZERO,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.SIZE)
    var size: Vec3f = Vec3f(DEFAULT_SIZE, DEFAULT_SIZE, DEFAULT_SIZE),
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.SHAPE)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Collider.Shape.HINT)
    var shape: ColliderShapeSpec = BoxShapeSpec,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.MODES)
    var modes: ColliderModes = ColliderModes(),
) : Component() {
    /** A collider builds nothing on the drawn model, so moving or resizing one never rebuilds it. */
    val orientation: QuatF get() = eulerRotation(rotation)

    /** The unit cube placed in the space of what the collider hangs on. */
    fun localMatrix(): Mat4f = MutableMat4f().translate(offset).rotate(orientation).scale(size)

    fun withModes(modes: ColliderModes): Collider = Collider(
        id = id,
        alignment = alignment,
        offset = offset,
        rotation = rotation,
        size = size,
        shape = shape,
        modes = modes,
    )

    companion object {
        const val TYPE_ID = "hollowengine:rig/collider"
        const val DEFAULT_SIZE = 0.25f
    }
}

/** Euler degrees as a rotation, applied X, then Y, then Z. */
internal fun eulerRotation(degrees: Vec3f): QuatF = MutableQuatF()
    .setIdentity()
    .rotate(degrees.x.deg, Vec3f.X_AXIS)
    .rotate(degrees.y.deg, Vec3f.Y_AXIS)
    .rotate(degrees.z.deg, Vec3f.Z_AXIS)
