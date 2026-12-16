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

private const val LANG = "hollowengine.gui.rig_editor.collider"

/** How a collider turns. */
@Serializable
enum class ColliderAlignment {
    /** Turns with its bone and with the entity: an oriented box. */
    @EditorName("$LANG.alignment.oriented")
    ORIENTED,

    /** Stays square to the world, only its center follows the bone: an axis-aligned box. */
    @EditorName("$LANG.alignment.world")
    WORLD,
}

/** What a collider takes part in. */
@Serializable
@SchemaType
data class ColliderModes(
    @EditorName("$LANG.modes.hit")
    @EditorDescription("$LANG.modes.hit.hint")
    val hit: Boolean = true,
    @EditorName("$LANG.modes.interact")
    @EditorDescription("$LANG.modes.interact.hint")
    val interact: Boolean = false,
    @EditorName("$LANG.modes.contact")
    @EditorDescription("$LANG.modes.contact.hint")
    val contact: ColliderContact = ColliderContact.NONE,
    @EditorName("$LANG.modes.force")
    @EditorDescription("$LANG.modes.force.hint")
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
    @EditorName("$LANG.contact.none")
    NONE,

    /** Shoves it aside, the way mobs shove each other. */
    @EditorName("$LANG.contact.push")
    PUSH,

    /** Stops it, and can be stood on; moving, it carries what stands on it. */
    @EditorName("$LANG.contact.solid")
    SOLID,
}

/**
 * A box on a bone, or on the model when it hangs on no bone.
 */
@Registerable
@AllowMultiple
@Syncable
@SerialName(Collider.TYPE_ID)
@EditorName("hollowengine.gui.rig_editor.kind_collider")
@EditorIcon("hollowengine:textures/gui/icons/rig/colliders.svg")
@EditorCategory("hollowengine.gui.component_categories.physics")
@RequiresExtension(SceneWorldSpace::class)
class Collider(
    @EditorName("$LANG.name")
    @EditorDescription("$LANG.name.hint")
    var id: String = "collider",
    @EditorName("$LANG.alignment")
    @EditorDescription("$LANG.alignment.hint")
    var alignment: ColliderAlignment = ColliderAlignment.ORIENTED,
    @EditorName("$LANG.offset")
    var offset: Vec3f = Vec3f.ZERO,
    /** Euler degrees, applied X, then Y, then Z. */
    @EditorName("$LANG.rotation")
    @EditorDescription("$LANG.rotation.hint")
    var rotation: Vec3f = Vec3f.ZERO,
    @EditorName("$LANG.size")
    var size: Vec3f = Vec3f(DEFAULT_SIZE, DEFAULT_SIZE, DEFAULT_SIZE),
    @EditorName("$LANG.shape")
    @EditorDescription("$LANG.shape.hint")
    var shape: ColliderShapeSpec = BoxShapeSpec,
    @EditorName("$LANG.modes")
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
