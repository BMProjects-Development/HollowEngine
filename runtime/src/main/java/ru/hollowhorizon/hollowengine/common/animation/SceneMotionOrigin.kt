package ru.hollowhorizon.hollowengine.common.animation

import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneCollision
import ru.hollowhorizon.hollowengine.common.scene.SceneSimulationStep
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerDegreesXyz

/** A fixed recording frame. Moving the object that supplied it cannot move the recording origin. */
class SceneMotionOrigin(space: SceneWorldSpace, val collision: SceneCollision = SceneCollision.RESPECT) {
    private val base = SceneWorldSpace(Vector3d(space.position), QuatF(space.rotation), Vec3f(space.scale))

    init {
        require(base.position.isFinite && base.rotation.sqrLength().isFinite() && base.rotation.sqrLength() > 0f)
        require(listOf(base.scale.x, base.scale.y, base.scale.z).all { it.isFinite() && it != 0f })
    }

    /** Position and rotation for insertion into local scene tracks. */
    fun capture(world: SceneWorldSpace): SceneWorldSpace {
        val inverse = base.rotation.orientation().conjugate()
        val point = inverse.transform(Vector3d(world.position).sub(base.position))
        point.div(base.scale.x.toDouble(), base.scale.y.toDouble(), base.scale.z.toDouble())
        return SceneWorldSpace(point, inverse.mul(world.rotation.orientation()).rotation())
    }

    internal fun place(sample: SceneMotion, current: SceneWorldSpace): SceneWorldSpace {
        val point = capture(current).position
        for (i in 0..2) if (sample.axes and (1 shl i) != 0) point.setComponent(i, sample.offset[i])
        val pose = SceneMotion(point, sample.turn, rotates = sample.rotates).from(base)
        return SceneWorldSpace(pose.position, if (sample.rotates) pose.rotation else current.rotation, current.scale)
    }

    internal fun advance(
        step: SceneSimulationStep, scene: Scene, start: SceneMotion, delta: SceneMotion, initial: Boolean,
    ) {
        if (delta.empty && (!initial || start.empty)) return
        val current = step.base(scene)
        val origin = if (initial) place(start, current) else current
        val frame = start.from(base)
        val displacement = delta.from(frame).position.sub(frame.position)
        val rotation = if (delta.rotates) origin.rotation.orientation().mul(delta.turn).rotation() else origin.rotation
        step.propose(scene, SceneWorldSpace(displacement.add(origin.position), rotation, current.scale), collision,
            rotates = delta.rotates || initial && start.rotates, continuous = origin.position == current.position)
    }
}

/** Complete partial XYZ tracks once, without adding keys to the document. */
internal fun AnimationAsset.withSceneDefaults(placement: SceneWorldSpace, includePosition: Boolean): AnimationAsset {
    val result = nodes.toMutableList()
    fun fill(property: NodeTrackProperty, value: Vec3f) {
        val target = SceneAddress.scene()
        val index = result.indexOfFirst { it.target == target && it.property == property }
        val track = result.getOrNull(index) ?: NodeAnimationTrack(property = property, target = target)
        if (track.rotationChannels != RotationChannels.XYZ) return
        val keyed = track.curves.filter { it.visible && it.keys.isNotEmpty() }
        val missing = listOf(value.x, value.y, value.z).mapIndexedNotNull { axis, v ->
            if (keyed.any { it.channel == axis }) null else TrackCurve(axis, true, listOf(CurveKey(0f, v)))
        }
        val completed = track.copy(curves = keyed + missing)
        if (index < 0) result.add(completed) else result[index] = completed
    }
    if (includePosition) placement.position.run {
        fill(NodeTrackProperty.POSITION, Vec3f(x.toFloat(), y.toFloat(), z.toFloat()))
    }
    fill(NodeTrackProperty.ROTATION, placement.rotation.eulerDegreesXyz())
    return copy(nodes = result)
}
