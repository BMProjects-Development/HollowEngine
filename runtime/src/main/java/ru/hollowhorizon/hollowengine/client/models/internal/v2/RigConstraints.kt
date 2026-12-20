package ru.hollowhorizon.hollowengine.client.models.internal.v2

import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorExpressionEvaluator
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace
import ru.hollowhorizon.hollowengine.common.scene.spatialScope
import ru.hollowhorizon.hollowengine.common.utils.math.*
import java.util.*
import kotlin.math.abs
import kotlin.math.sqrt

internal data class BoundIkChain(val bone: String, val bindingId: UUID, val chain: IkChain)

/** Solves IK on a model pose. A renderer can also scale the unskinned meshes on each stretched link. */
fun applyRigConstraintsToPose(
    pose: Collection<SceneObject>,
    context: AnimatorEvaluationContext,
    grounding: RigGroundingState? = null,
    scaleMeshes: ((SceneObject, Vec3f) -> Unit)? = null,
) {
    val chains = collectSceneIkChains(pose)
    if (chains.isEmpty()) {
        grounding?.pruneWeights(emptySet())
        return
    }
    val nodes = HashMap<String, SceneObject>()
    pose.forEach { nodes.putIfAbsent(it.poseName, it) }
    val stretch: (List<SceneObject>, Float) -> Unit = { links, factor ->
        if (factor != 1f || scaleMeshes != null) stretchBranches(links, factor, scaleMeshes)
    }
    val grounded = chains.filter { it.chain.ground }
    val planted = grounding?.takeIf { it.plantFeet && grounded.isNotEmpty() }
        ?.let { plantFeet(grounded, nodes, context, it) } ?: emptyMap()

    val activeKeys = if (grounding != null) HashSet<String>(chains.size) else null
    chains.forEach { (bone, bindingId, chain) ->
        val end = nodes[bone] ?: return@forEach
        val key = groundKey(bone, bindingId)
        activeKeys?.add(key)
        if (!chain.ground) {
            solveChain(chain, end, context, goal = null, steps = false, stretch, grounding, key)
        } else {
            planted[key]?.let {
                solveChain(chain, end, context, it.goal, steps = it.raised, stretch, grounding, key)
            }
        }
    }
    if (grounding != null && activeKeys != null) {
        grounding.pruneWeights(activeKeys)
    }
}

private fun collectSceneIkChains(pose: Collection<SceneObject>): List<BoundIkChain> = buildList {
    for (node in pose) {
        if (!node.isActive) continue
        for ((id, component) in node.components) {
            if (component is IkChain && node.componentEnabled(id)) add(BoundIkChain(node.poseName, id, component))
        }
    }
}

/** [this] node's matrix in the space of its model in the rest pose, before anything animates it. */
fun SceneObject.restModelMatrix(): Mat4f {
    val above = poseParent ?: return restTransform.matrixF
    return above.restModelMatrix().mul(restTransform.matrixF, MutableMat4f())
}

/** The bones a chain hung on [end] bends, from its root down to [end] itself. */
fun IkChain.links(end: SceneObject): List<SceneObject> {
    val links = mutableListOf(end)
    while (links.size <= bones) links += links.last().poseParent ?: break
    return links.asReversed()
}

private fun SceneObject.ikModelRoot(): SceneObject? {
    var top = this
    while (true) top = top.poseParent ?: return top.parent
}

internal fun IkChain.targetMatrix(
    reference: SceneObject, state: RigGroundingState?, key: String, seconds: Float,
): Mat4f? {
    val point = targetPoint
    if (targetAddress != null || point == null) {
        state?.forgetPoint(key)
        return resolveIkNodeMatrix(targetAddress, reference)
    }
    if (!point.x.isFinite() || !point.y.isFinite() || !point.z.isFinite() || reference.spatialScope != null) return null
    val host = reference.scene.context.worldSpace()
    val world = when (pointSpace) {
        IkPointSpace.WORLD -> SceneWorldSpace(Vector3d(point.x, point.y, point.z))
        IkPointSpace.SCENE -> SceneWorldSpace(host.toWorld(point.toVec3f()), host.rotation)
    }
    val placement = state?.easePoint(key, point, pointSpace, world, seconds, blend) ?: world
    val local = host.matrixFrom(placement)
    val root = reference.ikModelRoot() ?: return local
    val inverse = MutableMat4f()
    if (!root.worldTransform.invert(inverse)) return null
    return inverse.mul(local)
}

/** Resolves a node into the model space of [reference]. */
fun resolveIkNodeMatrix(
    address: SceneAddress?,
    reference: SceneObject,
): Mat4f? {
    if (address == null) return null
    val modelRoot = reference.ikModelRoot()
    val (target, targetWorld) = reference.resolveAddressInOwnSpace(address) ?: return null
    if (target === modelRoot) return Mat4f.IDENTITY

    if (target.scene === reference.scene) {
        val chain = ArrayList<SceneObject>()
        var current: SceneObject? = target
        while (current != null && current !== modelRoot) {
            chain += current
            current = current.parent
        }
        if (current === modelRoot) {
            val result = MutableMat4f()
            for (index in chain.lastIndex downTo 0) {
                result.mul(chain[index].localTransform.matrixF)
            }
            return result
        }
    }

    if (modelRoot == null) return targetWorld
    val inverseRoot = MutableMat4f()
    if (modelRoot.worldTransform.invert(inverseRoot)) return inverseRoot.mul(targetWorld)
    return targetWorld
}

private fun solveChain(
    chain: IkChain,
    end: SceneObject,
    context: AnimatorEvaluationContext,
    goal: Vec3f?,
    steps: Boolean,
    stretchGeometry: (List<SceneObject>, Float) -> Unit,
    grounding: RigGroundingState?,
    stateKey: String,
) {
    val links = chain.links(end)
    if (links.size < 2 || links.any { !it.acceptsPose }) return

    val targetWeight = AnimatorExpressionEvaluator.float(chain.weight, context, 0f).coerceIn(0f, 1f)
    val state = grounding?.takeIf { context.entity != null || context.deltaTime > 0f }
    val weight = if (state != null && !chain.ground) {
        state.easeWeight(stateKey, targetWeight, context.deltaTime, chain.blend, initial = 0f)
    } else {
        targetWeight
    }
    if (weight <= 0f) {
        if (chain.stretch > 1f) stretchGeometry(links, 1f)
        return
    }

    val joints = links.map { it.modelMatrix().getTranslation() }
    val target = chain.targetMatrix(end, state, stateKey, if (chain.ground) 0f else context.deltaTime)
    val reached = goal ?: target?.getTranslation() ?: joints.last()
    if (reached.distance(joints.last()) < UNMOVED && (chain.end != IkEndRotation.TARGET || target == null)) {
        if (chain.stretch > 1f) stretchGeometry(links, 1f)
        return
    }

    val pole = resolveIkNodeMatrix(chain.poleAddress, end)?.getTranslation()
    val bendAxis = IkSolver.rotate(Vec3f.X_AXIS, links.first().modelRotation())
    val reach = restReach(links)
    var solution = IkSolver.solve(joints, reached, pole, bendAxis, chain.stretch, reach)
    if (steps && links.size == 3 && reached.y - joints.last().y > RAISED) {
        keepShin(joints, reached, solution.joints[1])?.let { (foot, ahead) ->
            solution = IkSolver.solve(joints, foot, pole ?: ahead, bendAxis, chain.stretch, reach)
        }
    }

    val stretch = 1f + (solution.stretch - 1f) * weight
    if (stretch != 1f) {
        for (i in 1..links.lastIndex) {
            val pose = links[i].localTransform
            pose.translation.set(Vec3f(pose.translation) * stretch)
            pose.markDirty()
        }
    }
    if (chain.stretch > 1f) stretchGeometry(links, stretch)

    val original = links.map { MutableQuatF(it.localTransform.rotation) }
    val endRotation = links.last().modelRotation()
    val solved = arrayOfNulls<QuatF>(links.size)
    val current = joints.map { MutableVec3f(it) }
    var above: QuatF = links.first().poseParent?.modelRotation() ?: QuatF.IDENTITY

    for (i in 0 until links.lastIndex) {
        val turn = IkSolver.rotationBetween(current[i + 1] - current[i], solution.joints[i + 1] - solution.joints[i])
        for (j in i + 1..links.lastIndex) current[j].set(current[i] + IkSolver.rotate(current[j] - current[i], turn))
        val global = turn * (above * original[i])
        solved[i] = above.inverted() * global
        above = global
    }
    solved[links.lastIndex] = when (chain.end) {
        IkEndRotation.KEEP -> above.inverted() * endRotation
        IkEndRotation.TARGET -> above.inverted() * (target?.getRotation()?.norm() ?: endRotation)
        IkEndRotation.FOLLOW -> null
    }

    links.forEachIndexed { i, node ->
        val turn = solved[i] ?: return@forEachIndexed
        node.localTransform.rotation.set(original[i].mix(turn, weight).norm())
        node.localTransform.markDirty()
    }
}

private fun keepShin(joints: List<Vec3f>, goal: Vec3f, bent: Vec3f): Pair<Vec3f, Vec3f>? {
    val (hip, knee, foot) = joints
    val thigh = hip.distance(knee)
    val shin = knee.distance(foot)
    if (shin < MIN_LENGTH) return null
    val up = (knee - foot).normed()

    val forward = Vec3f(bent.x - (hip.x + goal.x) / 2f, 0f, bent.z - (hip.z + goal.z) / 2f)
    if (forward.length() < MIN_LENGTH) return null
    val along = forward.normed()

    val offset = goal + up * shin - hip
    val half = offset dot along
    val discriminant = half * half - (offset dot offset) + thigh * thigh
    if (discriminant < 0f) return null
    val root = sqrt(discriminant)
    val slide = -half + root
    val stepped = goal + along * slide
    return stepped to stepped + up * shin + along * AHEAD
}

/** How far a goal has to be raised over the animation before a leg steps up rather than just reaching. */
private const val RAISED = 1e-3f

/** How near the goal a chain's end already is for it to be left as animated. */
private const val UNMOVED = 1e-4f
private const val MIN_LENGTH = 1e-4f

/** How far ahead of the knee a leg with no pole is pointed, for it to bend the way it first did. */
private const val AHEAD = 4f

/** How far the end of the chain stands from its root in the rest pose, where the limb looks straight. */
private fun restReach(links: List<SceneObject>): Float {
    val rest = MutableMat4f(links.first().restTransform.matrixF)
    val root = rest.getTranslation()
    for (i in 1..links.lastIndex) rest.mul(links[i].restTransform.matrixF)
    return root.distance(rest.getTranslation())
}

/**
 * Stretches what each bone of the chain draws along the bone, by [factor].
 */
private fun stretchBranches(
    links: List<SceneObject>,
    factor: Float,
    scaleMeshes: ((SceneObject, Vec3f) -> Unit)?,
) {
    for (i in 0 until links.lastIndex) {
        val bone = links[i]
        val next = links[i + 1]
        val along = Vec3f(next.localTransform.translation)
        if (along.length() < 1e-5f) continue
        val axis = along.normed()
        val scale =
            Vec3f(1f + (factor - 1f) * abs(axis.x), 1f + (factor - 1f) * abs(axis.y), 1f + (factor - 1f) * abs(axis.z))

        scaleMeshes?.invoke(bone, scale)
        if (factor == 1f) continue
        bone.physicalChildren.forEach { child ->
            if (child === next || !child.acceptsPose || child.physicalChildren.any { it.modelSource != null }) return@forEach
            val transform = child.localTransform
            transform.translation.set(Vec3f(transform.translation) * scale)
            transform.scale.set(Vec3f(transform.scale) * scale)
            transform.markDirty()
        }
    }
}
