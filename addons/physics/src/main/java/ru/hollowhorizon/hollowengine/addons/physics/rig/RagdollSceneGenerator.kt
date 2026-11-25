package ru.hollowhorizon.hollowengine.addons.physics.rig

import ru.hollowhorizon.hollowengine.client.models.internal.rig.BoneBounds
import ru.hollowhorizon.hollowengine.client.models.internal.rig.ColliderSceneGenerator
import ru.hollowhorizon.hollowengine.client.models.internal.rig.GeneratedComponent
import ru.hollowhorizon.hollowengine.client.models.internal.rig.SceneGenerator
import ru.hollowhorizon.hollowengine.client.models.internal.rig.SceneMeshGeometry
import ru.hollowhorizon.hollowengine.common.colliders.Collider
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import kotlin.math.sqrt

/**
 * Generates [Collider], [RigidBody], and [Joint] components directly onto [SceneObject]s from enabled `Mesh` geometry.
 */
object RagdollSceneGenerator : SceneGenerator {
    const val ID = "hollowengine:physics/ragdoll_from_geometry"

    private const val BODY_ID = "body"
    private const val JOINT_ID = "joint"
    /** Geometry thinner than this on any side is a lid, a brow or a decal, which rides on the node above it. */
    private const val MIN_THICKNESS = 0.05f
    private val IDENTITY: Mat4f = MutableMat4f().setIdentity()

    override fun generate(root: SceneObject): List<GeneratedComponent> {
        val geometry = SceneMeshGeometry.collect(root)
        if (geometry.isEmpty()) return emptyList()
        val bodies = geometry.mapValues { (_, g) -> BoneBounds.around(g.corners) }
            .filterValues { it.thinnestSide >= MIN_THICKNESS }
        if (bodies.isEmpty()) return emptyList()

        val globals = sceneGlobals(bodies.keys, root)
        val parents = RagdollJointGrouping.parents(bodies, globals) { node, group ->
            node.hierarchyAncestor(group)
        }
        val takenNames = ColliderSceneGenerator.collectTakenColliderIds(root)

        return buildList {
            for ((target, _) in bodies) {
                if (target.components.any { (id, v) -> v is RigidBody && target.componentEnabled(id) }) continue
                if (target.components.none { (id, v) -> v is Collider && target.componentEnabled(id) }) {
                    val baseName = if (target.modelSource != null) target.poseName else target.name
                    val name = ColliderSceneGenerator.freeName(baseName, takenNames)
                    val geom = geometry.getValue(target)
                    ColliderSceneGenerator.fit(name, geom.corners, geom.proceduralMeshId)?.let { collider ->
                        takenNames += collider.id
                        add(GeneratedComponent(target, collider))
                    }
                }
                add(GeneratedComponent(target, RigidBody(id = BODY_ID)))
                parents[target]?.let { parent ->
                    add(
                        GeneratedComponent(
                            target,
                            Joint(
                                id = JOINT_ID,
                                parent = target.targetAddressOf(parent),
                            ),
                        )
                    )
                }
            }
        }
    }

    private fun SceneObject.hierarchyAncestor(candidates: Set<SceneObject>): SceneObject? {
        var current = poseParent ?: parent
        while (current != null) {
            if (current in candidates) return current
            current = current.poseParent ?: current.parent
        }
        return null
    }

    private fun sceneGlobals(nodes: Collection<SceneObject>, root: SceneObject): Map<SceneObject, Mat4f> {
        val globals = HashMap<SceneObject, Mat4f>(nodes.size * 2)
        val visiting = HashSet<SceneObject>()
        fun resolve(node: SceneObject): Mat4f {
            globals[node]?.let { return it }
            if (node === root) return IDENTITY.also { globals[node] = it }
            check(visiting.add(node)) { "Cycle in SceneObject hierarchy" }
            val local = if (node.modelSource != null) node.restTransform.matrixF else node.localTransform.matrixF
            val parent = (node.poseParent ?: node.parent)?.let(::resolve)
            val result = parent?.mul(local, MutableMat4f()) ?: local
            globals[node] = result
            visiting.remove(node)
            return result
        }
        nodes.forEach(::resolve)
        return globals
    }
}

private object RagdollJointGrouping {
    fun parents(
        bodies: Map<SceneObject, BoneBounds>,
        globals: Map<SceneObject, Mat4f>,
        findAncestor: (SceneObject, Set<SceneObject>) -> SceneObject?,
    ): Map<SceneObject, SceneObject> {
        val parents = HashMap<SceneObject, SceneObject>()
        val tops = ArrayList<SceneObject>()
        bodies.keys.forEach { bone ->
            val above = findAncestor(bone, bodies.keys)
            if (above == null) tops += bone else parents[bone] = above
        }

        val main = tops.maxBy { bodies.getValue(it).volume }
        val joined = HashSet(bodies.keys.filter { it.isUnder(main, findAncestor) })
        val waiting = tops.filterTo(ArrayList()) { it !== main }
        while (waiting.isNotEmpty()) {
            val (top, nearest) = waiting.flatMap { top ->
                val pivot = globals[top]?.origin() ?: return@flatMap emptyList()
                joined.map { body -> Triple(top, body, distance(pivot, body, bodies.getValue(body), globals)) }
            }.minByOrNull { it.third } ?: break
            parents[top] = nearest
            waiting.remove(top)
            joined += bodies.keys.filter { it.isUnder(top, findAncestor) }
        }
        return parents
    }

    private fun distance(point: Vec3f, bone: SceneObject, box: BoneBounds, globals: Map<SceneObject, Mat4f>): Float {
        val inverse = MutableMat4f().set(globals[bone] ?: return Float.MAX_VALUE)
        if (!inverse.invert()) return Float.MAX_VALUE
        val local = inverse.transform(point, 1f, MutableVec3f())
        val x = maxOf(box.min.x - local.x, 0f, local.x - box.max.x)
        val y = maxOf(box.min.y - local.y, 0f, local.y - box.max.y)
        val z = maxOf(box.min.z - local.z, 0f, local.z - box.max.z)
        return sqrt(x * x + y * y + z * z)
    }

    private val BoneBounds.volume: Float get() = size.x * size.y * size.z

    private fun Mat4f.origin(): Vec3f = Vec3f(transform(Vec3f.ZERO, 1f, MutableVec3f()))

    private fun SceneObject.isUnder(
        ancestor: SceneObject,
        findAncestor: (SceneObject, Set<SceneObject>) -> SceneObject?,
    ): Boolean = this === ancestor || findAncestor(this, setOf(ancestor)) != null
}
