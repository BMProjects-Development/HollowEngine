package ru.hollowhorizon.hollowengine.common.animation

import ru.hollowhorizon.hollowengine.common.scene.SceneConstraintSolver
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.*

/** Compose all driven axes once, after animation and before constraints. */
internal class DrivenTransforms {
    private class Pose(val node: SceneObject) {
        val base = TrsTransformF()
        val values = mutableMapOf<DriverTransform, FloatArray>()
        var applied = false

        fun restore() {
            if (!applied || node.isRemoved || node.scene.isClosed) return
            SceneConstraintSolver.restore(node)
            node.localTransform.set(base)
            applied = false
        }

        fun apply() {
            if (applied || node.isRemoved || node.scene.isClosed || values.isEmpty()) return
            SceneConstraintSolver.restore(node)
            base.set(node.localTransform)
            val rotation = values[DriverTransform.ROTATION]?.let { angles ->
                eulerRotationXyz(angles.overlay(base.rotation.eulerDegreesXyz()))
            } ?: base.rotation
            node.localTransform.setCompositionOf(
                values[DriverTransform.POSITION]?.overlay(base.translation) ?: base.translation,
                rotation,
                values[DriverTransform.SCALE]?.overlay(base.scale) ?: base.scale,
            )
            applied = true
        }

        private fun FloatArray.overlay(base: Vec3f) = Vec3f(
            if (this[0].isFinite()) this[0] else base.x,
            if (this[1].isFinite()) this[1] else base.y,
            if (this[2].isFinite()) this[2] else base.z,
        )
    }

    private val poses = mutableMapOf<SceneObject, Pose>()

    fun read(node: SceneObject, part: DriverTransform, axis: Int): Float {
        poses[node]?.values?.get(part)?.get(axis)?.takeIf(Float::isFinite)?.let { return it }
        val pose = SceneConstraintSolver.unconstrainedPose(node)
        val vector = when (part) {
            DriverTransform.POSITION -> pose.translation
            DriverTransform.ROTATION -> pose.rotation.eulerDegreesXyz()
            DriverTransform.SCALE -> pose.scale
        }
        return when (axis) {
            0 -> vector.x
            1 -> vector.y
            else -> vector.z
        }
    }

    fun restore(node: SceneObject) { poses[node]?.restore() }

    fun set(node: SceneObject, part: DriverTransform, axis: Int, value: Float) {
        val pose = poses.getOrPut(node) { Pose(node) }
        pose.values.getOrPut(part) { FloatArray(3) { Float.NaN } }[axis] = value
    }

    fun release(node: SceneObject, part: DriverTransform, axis: Int) {
        val pose = poses[node] ?: return
        val values = pose.values[part] ?: return
        val wasApplied = pose.applied
        pose.restore()
        values[axis] = Float.NaN
        if (values.none(Float::isFinite)) pose.values.remove(part)
        if (pose.values.isEmpty()) poses.remove(node) else if (wasApplied) pose.apply()
    }

    fun forget(node: SceneObject) {
        poses[node]?.applied = false
    }

    fun apply() = poses.values.forEach { it.apply() }

    fun rest(node: SceneObject) = poses[node]?.takeIf { it.applied }?.base

    fun collectRestPoses(into: MutableMap<SceneObject, TrsTransformF>) {
        for ((node, pose) in poses) if (pose.applied && !node.isRemoved) into.putIfAbsent(node, pose.base)
    }
}
