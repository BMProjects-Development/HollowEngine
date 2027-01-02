package ru.hollowhorizon.hollowengine.addons.physics.collider

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.addons.physics.generated.Lang
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorDescription
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.colliders.ColliderShapeSpec
import ru.hollowhorizon.hollowengine.common.colliders.ColliderShapeType
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.generated.Lang as CoreLang

private const val LANG = CoreLang.Hollowengine.Gui.RigEditor.Collider.SHAPE

/** Which axis of the collider's box a round shape stands along. */
@Serializable
enum class ShapeAxis {
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.Shape.Axis.X)
    X,

    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.Shape.Axis.Y)
    Y,

    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.Shape.Axis.Z)
    Z,
}

/** The largest ball the box holds. */
@Serializable
@SerialName(SphereColliderShape.TYPE_ID)
data object SphereColliderShape : ColliderShapeSpec() {
    override fun copyForSchema() = this

    const val TYPE_ID = "hollowengine:physics/collider/sphere"
}

/** A rod with round ends, as long as the box along [axis] and as thick as its thinner side across. */
@Serializable
@SerialName(CapsuleColliderShape.TYPE_ID)
@SchemaType
data class CapsuleColliderShape(
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.Shape.AXIS)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Collider.Shape.Axis.HINT)
    val axis: ShapeAxis = ShapeAxis.Y,
) : ColliderShapeSpec() {
    companion object {
        const val TYPE_ID = "hollowengine:physics/collider/capsule"
    }
}

/** A drum, as long as the box along [axis] and as thick as its thinner side across. */
@Serializable
@SerialName(CylinderColliderShape.TYPE_ID)
@SchemaType
data class CylinderColliderShape(
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.Shape.AXIS)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Collider.Shape.Axis.HINT)
    val axis: ShapeAxis = ShapeAxis.Y,
) : ColliderShapeSpec() {
    companion object {
        const val TYPE_ID = "hollowengine:physics/collider/cylinder"
    }
}

/**
 * The smallest convex shape around [points], given in the box's own measure.
 */
@Serializable
@SerialName(HullColliderShape.TYPE_ID)
@SchemaType
data class HullColliderShape(
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.Shape.POINTS)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Collider.Shape.Points.HINT)
    val points: List<Vec3f> = OCTAHEDRON,
) : ColliderShapeSpec() {
    companion object {
        const val TYPE_ID = "hollowengine:physics/collider/hull"

        /** What a new hull starts as: a point in the middle of each face of the box. */
        val OCTAHEDRON = listOf(
            Vec3f(1f, 0f, 0f), Vec3f(-1f, 0f, 0f),
            Vec3f(0f, 1f, 0f), Vec3f(0f, -1f, 0f),
            Vec3f(0f, 0f, 1f), Vec3f(0f, 0f, -1f),
        )
    }
}

internal object PhysicsColliderShapes {
    val TYPES: List<ColliderShapeType<*>> = listOf(
        ColliderShapeType(SphereColliderShape.TYPE_ID, SphereColliderShape::class, SphereColliderShape.serializer(), Lang.Hollowengine.Gui.RigEditor.Collider.Shape.SPHERE),
        ColliderShapeType(CapsuleColliderShape.TYPE_ID, CapsuleColliderShape::class, CapsuleColliderShape.serializer(), Lang.Hollowengine.Gui.RigEditor.Collider.Shape.CAPSULE),
        ColliderShapeType(CylinderColliderShape.TYPE_ID, CylinderColliderShape::class, CylinderColliderShape.serializer(), Lang.Hollowengine.Gui.RigEditor.Collider.Shape.CYLINDER),
        ColliderShapeType(HullColliderShape.TYPE_ID, HullColliderShape::class, HullColliderShape.serializer(), Lang.Hollowengine.Gui.RigEditor.Collider.Shape.HULL),
    )
}
