package ru.hollowhorizon.hollowengine.addons.physics.rig

import ru.hollowhorizon.hollowengine.addons.physics.rotated
import ru.hollowhorizon.hollowengine.client.models.internal.rig.RigOverlay
import ru.hollowhorizon.hollowengine.client.models.internal.v2.poseChildren
import ru.hollowhorizon.hollowengine.client.render.DebugLines
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.MutableQuatF
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

/**
 * Joints that hold a [SceneObject] rig's physics bodies together, drawn at their live transforms.
 */
object PhysicsRigOverlay : RigOverlay {
    const val ID = "hollowengine:physics/bodies"

    override fun draw(root: SceneObject, lines: DebugLines.Batch, selected: String?) {
        val nodes = collectActiveNodes(root)
        val bodies = nodes.filter { it.hasEnabledRigidBody() }
        if (bodies.isEmpty()) return

        val bodySet = bodies.toSet()
        val position = MutableVec3f()
        val rotation = MutableQuatF()

        bodies.forEach { node ->
            node.worldTransform.decompose(position, rotation, null)

            node.firstEnabledJoint()?.let { joint ->
                val parent = joint.parent?.let(node::resolveAddress)?.takeIf { it !== node && it in bodySet }
                    ?: node.bodyAncestor(bodySet)
                    ?: return@let
                lines.line(node.origin(), parent.origin(), JOINT_COLOR)

                val isSelected = selected != null &&
                    ((node.modelSource != null && node.poseName == selected) || node.name == selected)
                if (isSelected) drawLimits(lines, node, joint.limits, QuatF(rotation))
            }
        }
    }

    private fun SceneObject.hasEnabledRigidBody(): Boolean =
        components.any { (id, value) -> value is RigidBody && componentEnabled(id) }

    private fun SceneObject.firstEnabledJoint(): Joint? =
        components.entries.firstNotNullOfOrNull { (id, value) ->
            if (value is Joint && componentEnabled(id)) value else null
        }

    private fun collectActiveNodes(root: SceneObject): List<SceneObject> {
        val collected = ArrayList<SceneObject>()
        fun visit(node: SceneObject) {
            if (node.isRemoved || !node.isActive) return
            collected += node
            for (child in node.children) visit(child)
        }
        visit(root)
        return collected
    }

    private fun drawLimits(lines: DebugLines.Batch, node: SceneObject, limits: JointLimits, rotation: QuatF) {
        val origin = node.origin()
        val nextChild = node.poseChildren.firstOrNull() ?: node.children.firstOrNull()
        val radius = nextChild?.let { (it.origin() - origin).length() * LIMIT_REACH }
            ?.takeIf { it > MIN_LIMIT_RADIUS } ?: DEFAULT_LIMIT_RADIUS

        AXES.forEachIndexed { index, axis ->
            val limit = limits.axes[index]
            if (limit.isLocked) return@forEachIndexed

            lines.sector(
                center = origin,
                axis = axis.rotated(rotation),
                zero = AXES[(index + 1) % AXES.size].rotated(rotation),
                from = limit.min,
                to = limit.max,
                radius = radius,
                color = AXIS_COLORS[index],
            )
        }
    }

    private fun SceneObject.origin(): Vec3f = MutableVec3f().also { worldTransform.transform(Vec3f.ZERO, 1f, it) }

    private fun SceneObject.bodyAncestor(bodies: Set<SceneObject>): SceneObject? {
        var current = parent
        while (current != null) {
            if (current in bodies) return current
            current = current.parent
        }
        return null
    }

    private val JOINT_COLOR = 0xCCFF66CC.toInt()

    private val AXES = listOf(Vec3f.X_AXIS, Vec3f.Y_AXIS, Vec3f.Z_AXIS)
    private val AXIS_COLORS = listOf(0xAAFF4040.toInt(), 0xAA40FF40.toInt(), 0xAA5A8CFF.toInt())

    private const val LIMIT_REACH = 0.45f
    private const val MIN_LIMIT_RADIUS = 0.02f
    private const val DEFAULT_LIMIT_RADIUS = 0.12f
}
