package ru.hollowhorizon.hollowengine.client.models.internal.v2

import ru.hollowhorizon.hollowengine.client.models.internal.Material
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.internal.SkinPose
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.RenderPipeline
import ru.hollowhorizon.hollowengine.common.models.MaterialOverride
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshSource
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

/**
 * Runtime binding of one imported [Primitive] to its owning [SceneObject] and resolved [Material].
 */
class MeshSurface(
    val primitive: Primitive,
    val owner: SceneObject,
    private val defaultMaterial: Material,
    private val poseNodes: () -> Map<Int, SceneObject>,
    private val resolveMaterial: (String, Material) -> Material = { _, fallback -> fallback },
) {
    private var stretchScale: Vec3f? = null
    private var stretchedMatrix: MutableMat4f? = null
    private var stretchedVersion = -1
    private var cachedMaterialRevision = -1
    private var cachedMaterial: Material = defaultMaterial

    val material: Material
        get() {
            val revision = owner.branchRevision
            if (cachedMaterialRevision != revision) {
                val override = owner.activeMaterialOverride()
                cachedMaterial = if (override != null) resolveMaterial(override, defaultMaterial) else defaultMaterial
                cachedMaterialRevision = revision
            }
            return cachedMaterial
        }

    val matrix: Mat4f
        get() {
            val scale = stretchScale ?: return owner.worldTransform
            val world = owner.worldTransform
            val version = owner.worldVersion
            val cached = stretchedMatrix
            if (cached != null && stretchedVersion == version) return cached
            val next = (cached ?: MutableMat4f()).set(world).scale(scale)
            stretchedMatrix = next
            stretchedVersion = version
            return next
        }

    val morphWeights: FloatArray get() = owner.morphWeights
    internal var replaced = false
    val isVisible: Boolean get() = owner.isActive && owner.modelVisible && !replaced && owner.isAssetMeshEnabled()

    private var skinPose: SkinPose? = null

    internal fun setStretchScale(scale: Vec3f?) {
        val normalized = scale?.takeUnless { it.x == 1f && it.y == 1f && it.z == 1f }
        if (stretchScale == normalized) return
        stretchScale = normalized
        stretchedVersion = -1
    }

    fun skinMatrices(): Array<Mat4f> {
        val pose = skinPose ?: checkNotNull((owner.source as NodeDefinition).skin).pose().also { skinPose = it }
        return pose.compute(matrix, poseNodes())
    }

    /** Only a skinned or morphed primitive draws itself; the model draws its static ones together. */
    fun collectCommands(pipeline: RenderPipeline) {
        if (primitive.isDynamic) primitive.setupPipeline(pipeline, this)
    }
}

private fun SceneObject.isAssetMeshEnabled(): Boolean {
    for ((id, component) in components) {
        if (component is Mesh && component.source is MeshSource.Asset) {
            return componentEnabled(id)
        }
    }
    return true
}

private fun SceneObject.activeMaterialOverride(): String? {
    for ((id, component) in components) {
        if (component is MaterialOverride && componentEnabled(id) && component.material.isNotBlank()) {
            return component.material
        }
    }
    return null
}
