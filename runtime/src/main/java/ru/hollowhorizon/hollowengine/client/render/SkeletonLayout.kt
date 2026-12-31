package ru.hollowhorizon.hollowengine.client.render

import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.v2.definition
import ru.hollowhorizon.hollowengine.client.models.internal.v2.walkPoseNodes
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.models.poseIndex
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.forEachSpatialRoot
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.parentTransform
import ru.hollowhorizon.hollowengine.common.scene.sharesSpaceWith
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

/**
 * One bone as it is drawn. From a joint to wherever the bone reaches.
 */
class SkeletonBone(
    val node: SceneObject,
    val head: Vec3f,
    val tail: Vec3f,
    val roll: Vec3f,
    val links: List<Vec3f>,
) {
    val name: String get() = node.poseName
}

/**
 * Lays bones out from the bind pose across any [SceneObject] hierarchy (single models, multi-model
 * assemblies, and nested models), then follows the current pose: which child a bone reaches to and
 * where a bone without one ends are settled once at rest, so rotating a bone never makes its parent
 * swap the child it points at.
 */
object SkeletonLayout {
    fun of(root: SceneObject): List<SkeletonBone> {
        val layout = ArrayList<SkeletonBone>()
        root.forEachSpatialRoot { collectFrom(it, layout) }
        return layout
    }

    private fun collectFrom(node: SceneObject, into: MutableList<SkeletonBone>) {
        if (node.isRemoved || !node.isActive) return
        if (node.modelSource is NodeDefinition) {
            val bones = boneNodes(listOf(node))
            val parentRest = node.parentTransform ?: Mat4f.IDENTITY
            trace(node, parentRest, parent = null, bones, into)
            return
        }
        val activeChildren = node.physicalChildren.filter { !it.isRemoved && it.isActive && it.sharesSpaceWith(node) }
        val poseRoots = activeChildren.filter { it.modelSource is NodeDefinition }
        val extraChildren = activeChildren.filter { it.modelSource !is NodeDefinition }
        if (poseRoots.isNotEmpty()) {
            val bones = boneNodes(poseRoots)
            val rootRest = node.worldTransform
            poseRoots.forEach { trace(it, rootRest, parent = null, bones, into) }
        }
        extraChildren.forEach { collectFrom(it, into) }
    }

    private fun boneNodes(poseRoots: List<SceneObject>): Set<Int>? {
        val all = poseRoots.flatMap { it.walkPoseNodes() }
        val joints = all.mapNotNull { it.definition.skin }.flatMap { it.jointsIds }.toSet()
        if (joints.isNotEmpty()) return joints

        val withoutGeometry = all.filter { it.definition.mesh == null }.mapTo(HashSet()) { it.poseIndex }
        return withoutGeometry.ifEmpty { null }
    }

    /** A bone in the bind pose: where it heads and how long it is there. */
    private class RestBone(val direction: Vec3f, val length: Float)

    private fun trace(
        node: SceneObject,
        parentRest: Mat4f,
        parent: RestBone?,
        bones: Set<Int>?,
        into: MutableList<SkeletonBone>,
    ) {
        if (node.isRemoved || !node.isActive) return
        val rest = parentRest.mul(node.definition.baseTransform.matrixF, MutableMat4f())
        val activeChildren = node.physicalChildren.filter { !it.isRemoved && it.isActive && it.sharesSpaceWith(node) }
        val nodeChildren = activeChildren.filter { it.modelSource is NodeDefinition }
        val extraChildren = activeChildren.filter { it.modelSource !is NodeDefinition }
        if (bones != null && node.poseIndex !in bones) {
            nodeChildren.forEach { trace(it, rest, parent, bones, into) }
            extraChildren.forEach { collectFrom(it, into) }
            return
        }

        val restHead = rest.origin()
        val heading = parent?.direction ?: rest.axis(Vec3f.Y_AXIS, restHead)
        val children = nodeChildren
            .filter { bones == null || it.poseIndex in bones }
            .map { it to rest.mul(it.definition.baseTransform.matrixF, MutableMat4f()).origin() }
        val chain = children.chainChild(restHead, heading)
        val restTail = chain?.second ?: (restHead + heading * stubLength(parent))

        val head = node.worldTransform.origin()
        into += SkeletonBone(
            node = node,
            head = head,
            tail = chain?.first?.worldTransform?.origin() ?: node.posed(restTail, rest),
            roll = node.worldTransform.axis(Vec3f.Z_AXIS, head),
            links = children.filter { it !== chain }.map { it.first.worldTransform.origin() },
        )

        val restBone = (restTail - restHead).let { RestBone(it.directionOr(heading), it.length()) }
        nodeChildren.forEach { trace(it, rest, restBone, bones, into) }
        extraChildren.forEach { collectFrom(it, into) }
    }

    /** Where [restPoint], held by this node in the bind pose, is now. */
    private fun SceneObject.posed(restPoint: Vec3f, rest: Mat4f): Vec3f {
        val inverse = MutableMat4f()
        if (!rest.invert(inverse)) return restPoint
        val local = inverse.transform(restPoint, 1f, MutableVec3f())
        return worldTransform.transform(local, 1f, MutableVec3f())
    }

    private fun stubLength(parent: RestBone?): Float =
        (parent?.length ?: DEFAULT_LENGTH).coerceIn(MIN_STUB_LENGTH, MAX_STUB_LENGTH)

    private fun List<Pair<SceneObject, Vec3f>>.chainChild(head: Vec3f, heading: Vec3f): Pair<SceneObject, Vec3f>? {
        if (isEmpty()) return null

        val aligned = mapNotNull { child ->
            val offset = child.second - head
            if (offset.length() < MIN_LENGTH) null else child to (offset.normed() dot heading)
        }
        if (aligned.size == 1) return aligned[0].first

        val best = aligned.maxByOrNull { it.second } ?: return null
        if (best.second < MIN_ALIGNMENT) return null
        return aligned.first { it.second >= best.second - TIE }.first
    }

    private fun Mat4f.origin(): Vec3f = transform(Vec3f.ZERO, 1f, MutableVec3f())

    private fun Mat4f.axis(axis: Vec3f, origin: Vec3f): Vec3f =
        (transform(axis, 1f, MutableVec3f()) - origin).directionOr(axis)

    private fun Vec3f.directionOr(fallback: Vec3f): Vec3f = if (length() < MIN_LENGTH) fallback else normed()

    internal const val MIN_LENGTH = 1.0e-4f
    private const val DEFAULT_LENGTH = 0.1f
    private const val MIN_STUB_LENGTH = 0.03f
    private const val MAX_STUB_LENGTH = 0.12f
    private const val MIN_ALIGNMENT = 0.3f
    private const val TIE = 1.0e-3f
}

val SkeletonBone.length: Float get() = (tail - head).length()

val SkeletonBone.direction: Vec3f
    get() = (tail - head).let { if (it.length() < SkeletonLayout.MIN_LENGTH) Vec3f.Y_AXIS else it.normed() }
