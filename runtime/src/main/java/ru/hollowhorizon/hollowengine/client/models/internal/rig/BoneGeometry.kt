package ru.hollowhorizon.hollowengine.client.models.internal.rig

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshSource
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.models.ServerSceneModels
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.IdentityHashMap
import ru.hollowhorizon.hollowengine.client.models.internal.BoneGeometry as InternalBoneGeometry

/** Measured corners of enabled geometry belonging to one target [SceneObject] in that object's local space. */
class MeshTargetGeometry(
    val target: SceneObject,
    val corners: List<Vec3f>,
    val proceduralMeshId: ResourceLocation? = null,
)

/** A box around the geometry a bone holds, in that bone's own space. */
class BoneBounds(val min: Vec3f, val max: Vec3f) {
    val thinnestSide: Float get() = minOf(max.x - min.x, max.y - min.y, max.z - min.z)
    val center: Vec3f get() = Vec3f((min.x + max.x) / 2f, (min.y + max.y) / 2f, (min.z + max.z) / 2f)
    val size: Vec3f get() = Vec3f(max.x - min.x, max.y - min.y, max.z - min.z)
    val largestSide: Float get() = maxOf(max.x - min.x, max.y - min.y, max.z - min.z)

    companion object {
        /** The box around [points]. */
        fun around(points: List<Vec3f>) = BoneBounds(
            Vec3f(points.minOf { it.x }, points.minOf { it.y }, points.minOf { it.z }),
            Vec3f(points.maxOf { it.x }, points.maxOf { it.y }, points.maxOf { it.z }),
        )
    }
}

/**
 * Measures what geometry each bone of a model carries, in its bind pose: what rig generators start from
 * when they fit a box or a body to a bone.
 */
object BoneGeometry {
    /** The nodes that are bones: the joints of a skin, or for a model without one, every node that only groups others. */
    fun boneNodes(nodes: Collection<SceneObject>): Set<SceneObject> {
        val joints = nodes.flatMap { it.source.skinJoints }.toSet()
        if (joints.isNotEmpty()) return nodes.filterTo(LinkedHashSet()) { it.poseIndex in joints }

        val parents = nodes.mapNotNullTo(HashSet()) { it.poseParent }
        return nodes.filterTo(LinkedHashSet()) { !it.source.hasMesh && it in parents }
    }

    internal fun intoBoneSpace(node: SceneObject, bone: SceneObject, bindGlobals: Map<Int, Mat4f>): Mat4f? {
        if (node === bone) return IDENTITY

        val nodeGlobal = bindGlobals[node.poseIndex] ?: return null
        val boneGlobal = bindGlobals[bone.poseIndex] ?: return null
        val inverse = MutableMat4f().set(boneGlobal)
        if (!inverse.invert()) return null
        return inverse.mul(nodeGlobal, MutableMat4f())
    }

    /** Where every node stands in model space in the bind pose, by node index. */
    fun bindGlobalsOf(nodes: Collection<SceneObject>): Map<Int, Mat4f> {
        val globals = HashMap<Int, Mat4f>(nodes.size)
        val byIndex = nodes.associateBy { it.poseIndex }
        require(byIndex.size == nodes.size) { "Duplicate model node indices" }
        val visiting = HashSet<Int>()
        fun resolve(node: SceneObject): Mat4f {
            globals[node.poseIndex]?.let { return it }
            check(visiting.add(node.poseIndex)) { "Cycle in model pose hierarchy" }
            val local = node.restTransform.matrixF
            val parent = node.poseParent?.takeIf { byIndex[it.poseIndex] === it }?.let(::resolve)
            val result = parent?.mul(local, MutableMat4f()) ?: local
            globals[node.poseIndex] = result
            visiting.remove(node.poseIndex)
            return result
        }
        nodes.forEach(::resolve)
        return globals
    }

    private val IDENTITY: Mat4f = MutableMat4f().setIdentity()
}

/** The nearest bone above this node. */
fun SceneObject.boneAncestor(bones: Set<SceneObject>): SceneObject? {
    var current = poseParent
    while (current != null) {
        if (current in bones) return current
        current = current.poseParent
    }
    return null
}

/**
 * Measures geometry carried by enabled [Mesh] components (and fallback model primitives when no [Mesh]
 * component exists) across a [SceneObject] subtree, grouping model child meshes under their owning bone.
 */
object SceneMeshGeometry {
    private class Accumulator(
        val corners: MutableList<Vec3f> = ArrayList(),
        var proceduralMeshId: ResourceLocation? = null,
        var mixedProcedural: Boolean = false,
    ) {
        fun recordSource(proceduralId: ResourceLocation?) {
            if (proceduralId == null) {
                mixedProcedural = true
                proceduralMeshId = null
            } else if (!mixedProcedural) {
                if (proceduralMeshId == null) proceduralMeshId = proceduralId
                else if (proceduralMeshId != proceduralId) {
                    mixedProcedural = true
                    proceduralMeshId = null
                }
            }
        }
    }

    private class ModelGroup(
        val modelRoot: SceneObject,
        val nodes: List<SceneObject>,
        val nodesByIndex: Map<Int, SceneObject>,
        val bones: Set<SceneObject>,
        val bindGlobals: Map<Int, Mat4f>,
    )

    fun collect(
        root: SceneObject,
        resolveAssetModel: (String) -> Model? = ::resolveDefaultAssetModel,
    ): Map<SceneObject, MeshTargetGeometry> {
        if (root.isRemoved || !root.isActive) return emptyMap()
        val persistentOnly = root.isPersistent
        val activeNodes = ArrayList<SceneObject>()
        val groupedNodes = LinkedHashMap<SceneObject, MutableList<SceneObject>>()

        fun visit(node: SceneObject) {
            if (node.isRemoved || !node.isActive) return
            if (persistentOnly && !node.isPersistent) return
            activeNodes += node
            if (node.modelSource != null) {
                enclosingModelRoot(node)?.let { modelRoot ->
                    groupedNodes.getOrPut(modelRoot) { ArrayList() } += node
                }
            }
            for (child in node.physicalChildren) visit(child)
        }
        visit(root)
        if (activeNodes.isEmpty()) return emptyMap()

        val groups = groupedNodes.mapValues { (modelRoot, list) ->
            ModelGroup(
                modelRoot = modelRoot,
                nodes = list,
                nodesByIndex = list.associateBy { it.poseIndex },
                bones = BoneGeometry.boneNodes(list),
                bindGlobals = BoneGeometry.bindGlobalsOf(list),
            )
        }
        val groupByNode = IdentityHashMap<SceneObject, ModelGroup>()
        for (group in groups.values) {
            for (node in group.nodes) groupByNode[node] = group
        }

        val assetCache = HashMap<String, Model?>()
        fun asset(path: String): Model? {
            if (path.isBlank()) return null
            return if (path in assetCache) assetCache[path]
            else resolveAssetModel(path).also { assetCache[path] = it }
        }

        val accumulated = LinkedHashMap<SceneObject, Accumulator>()
        val seenSkinnedModels = HashSet<Pair<ModelGroup, Model>>()
        val corner = MutableVec3f()

        fun addBox(target: SceneObject, min: Vec3f, max: Vec3f, transform: Mat4f?, proceduralId: ResourceLocation?) {
            val entry = accumulated.getOrPut(target) { Accumulator() }
            entry.recordSource(proceduralId)
            repeat(CORNERS) { index ->
                corner.set(
                    if (index and 1 == 0) min.x else max.x,
                    if (index and 2 == 0) min.y else max.y,
                    if (index and 4 == 0) min.z else max.z,
                )
                entry.corners += if (transform != null) {
                    Vec3f(transform.transform(corner, 1f, MutableVec3f()))
                } else {
                    Vec3f(corner)
                }
            }
        }

        fun addSkinned(group: ModelGroup, bounds: Map<Int, Bounds3f>) {
            for ((jointIndex, box) in bounds) {
                val jointNode = group.nodesByIndex[jointIndex] ?: continue
                addBox(jointNode, box.min, box.max, transform = null, proceduralId = null)
            }
        }

        fun addRigidBox(node: SceneObject, local: Bounds3f, group: ModelGroup?) {
            if (group != null && node !in group.bones) {
                val bone = node.boneAncestor(group.bones)
                val toBone = bone?.let { BoneGeometry.intoBoneSpace(node, it, group.bindGlobals) }
                if (bone != null && toBone != null) {
                    addBox(bone, local.min, local.max, toBone, proceduralId = null)
                    return
                }
            }
            addBox(node, local.min, local.max, transform = null, proceduralId = null)
        }

        for (node in activeNodes) {
            val meshComponents = node.components.entries.filter { it.value is Mesh }
            val group = groupByNode[node]
            val def = node.modelSource as? NodeDefinition

            if (meshComponents.isNotEmpty()) {
                for ((id, raw) in meshComponents) {
                    if (!node.componentEnabled(id)) continue
                    val mesh = raw as Mesh
                    when (val src = mesh.source) {
                        is MeshSource.Procedural -> {
                            val local = mesh.localBounds() ?: continue
                            addBox(node, local.min, local.max, transform = null, proceduralId = src.id)
                        }

                        is MeshSource.Asset -> {
                            val mountedModel = group?.modelRoot?.let(ClientModelMount::ofRoot)?.model
                            val assetModel = mountedModel ?: asset(src.model)
                            val nodeDef = def ?: findAssetNode(assetModel, src.node)
                            val primitive = nodeDef?.mesh?.primitives?.getOrNull(src.primitive) ?: continue
                            val skin = nodeDef.skin
                            if (skin != null && primitive.hasSkinning && group != null) {
                                if (assetModel != null && assetModel.boneBounds.isNotEmpty()) {
                                    if (seenSkinnedModels.add(group to assetModel)) {
                                        addSkinned(group, assetModel.boneBounds)
                                    }
                                } else {
                                    addSkinned(group, InternalBoneGeometry.skinnedBounds(primitive, skin))
                                }
                            } else {
                                val local = primitive.localBounds ?: continue
                                addRigidBox(node, local, group)
                            }
                        }
                    }
                }
            } else if (def?.mesh != null && group != null) {
                val skin = def.skin
                for (primitive in def.mesh.primitives) {
                    if (skin != null && primitive.hasSkinning) {
                        addSkinned(group, InternalBoneGeometry.skinnedBounds(primitive, skin))
                    } else {
                        val local = primitive.localBounds ?: continue
                        addRigidBox(node, local, group)
                    }
                }
            }
        }

        return accumulated.mapValues { (target, entry) ->
            MeshTargetGeometry(target, entry.corners, entry.proceduralMeshId)
        }
    }

    private fun enclosingModelRoot(node: SceneObject): SceneObject? {
        var current: SceneObject? = node
        while (current != null && current.modelSource != null) {
            current = current.physicalParent
        }
        return current
    }

    private fun findAssetNode(model: Model?, nodeName: String): NodeDefinition? {
        model ?: return null
        return if (nodeName.isNotBlank()) model.nodes.firstOrNull { it.name == nodeName }
        else model.nodes.firstOrNull { it.mesh?.primitives?.isNotEmpty() == true }
    }

    internal fun resolveDefaultAssetModel(modelId: String): Model? {
        if (modelId.isBlank()) return null
        val location = ResourceLocation.tryParse(modelId)
        if (location != null) {
            ModelPrefabImporter.resolveModel(location, LogicalSide.CLIENT)?.let { return it }
            runCatching { HollowModelManager.getLoadedOrNull(location) }.getOrNull()?.let { return it }
        }
        return ServerSceneModels.resolveModel(modelId)
    }

    private const val CORNERS = 8
}
