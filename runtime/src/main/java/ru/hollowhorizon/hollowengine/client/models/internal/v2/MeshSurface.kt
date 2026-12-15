package ru.hollowhorizon.hollowengine.client.models.internal.v2

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture

import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.internal.SkinPose
import ru.hollowhorizon.hollowengine.client.models.internal.manager.PbrMaterials
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.source
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.*

/**
 * Runtime binding of one imported [Primitive] to its owning [SceneObject], [Mesh] component binding,
 * and resolved [PbrMaterial].
 */
class MeshSurface(
    val primitive: Primitive,
    val owner: SceneObject,
    private val defaultMaterial: PbrMaterial,
    private val poseNodes: () -> Map<Int, SceneObject>,
    val meshId: UUID? = null,
    private val resolveMaterial: (MaterialRef, PbrMaterial) -> PbrMaterial = { _, fallback -> fallback },
    private val customSkinMatrices: ((MeshSurface) -> Array<Mat4f>)? = null,
) {
    private var stretchScale: Vec3f? = null
    private var stretchedMatrix: MutableMat4f? = null
    private var suppressedBy: MutableSet<Any>? = null
    private var cachedMaterialRef: MaterialRef? = null
    private var cachedRegistryRevision = -1
    private var cachedMaterial: PbrMaterial = defaultMaterial
    internal var image: ResourceLocation? = null
    private var cachedImage: ResourceLocation? = null

    val material: PbrMaterial
        get() {
            val id = meshId ?: return defaultMaterial
            val configured = (owner.component(id) as? Mesh)?.material ?: MaterialRef.Default
            val registryRevision = PbrMaterials.revision
            if (cachedMaterialRef != configured || cachedRegistryRevision != registryRevision || cachedImage != image) {
                val base = resolveMaterial(configured, defaultMaterial)
                cachedMaterial = image?.let { base.copy(texture = ModelTexture.of(it)) } ?: base
                cachedImage = image
                cachedMaterialRef = configured
                cachedRegistryRevision = registryRevision
            }
            return cachedMaterial
        }

    val matrix: Mat4f
        get() {
            val scale = stretchScale ?: return owner.worldTransform
            val target = stretchedMatrix ?: MutableMat4f().also { stretchedMatrix = it }
            return target.set(owner.worldTransform).scale(scale)
        }

    val baseMorphWeights: FloatArray =
        if (primitive.weights.isEmpty()) EMPTY_MORPH_WEIGHTS else primitive.weights.copyOf()

    val morphWeights: FloatArray =
        if (baseMorphWeights.isEmpty()) EMPTY_MORPH_WEIGHTS else baseMorphWeights.copyOf()

    internal fun resetMorphWeights() {
        if (morphWeights.isNotEmpty()) baseMorphWeights.copyInto(morphWeights)
    }

    val isVisible: Boolean
        get() = owner.isActive && owner.isVisible && suppressedBy.isNullOrEmpty() && isMeshBindingEnabled()

    private var skinPose: SkinPose? = null

    /**
     * Marks or unmarks this surface as superseded by [modifier] (supporting stacked geometry modifiers
     * without clobbering each other's visibility state).
     */
    internal fun setSuppressedBy(modifier: Any, suppressed: Boolean): Boolean {
        val current = suppressedBy
        val wasSuppressed = !current.isNullOrEmpty()
        if (suppressed) {
            val set = current ?: LinkedHashSet<Any>().also { suppressedBy = it }
            set.add(modifier)
        } else if (current != null) {
            current.remove(modifier)
            if (current.isEmpty()) suppressedBy = null
        }
        return wasSuppressed != !suppressedBy.isNullOrEmpty()
    }

    internal fun setStretchScale(scale: Vec3f?) {
        val normalized = scale?.takeUnless { it.x == 1f && it.y == 1f && it.z == 1f }
        if (stretchScale == normalized) return
        stretchScale = normalized
    }

    fun skinMatrices(): Array<Mat4f> {
        customSkinMatrices?.let { return it(this) }
        val pose = skinPose ?: checkNotNull((owner.source as NodeDefinition).skin).pose().also { skinPose = it }
        return pose.compute(matrix, poseNodes())
    }

    private fun isMeshBindingEnabled(): Boolean {
        val id = meshId ?: return true
        return owner.component(id) == null || owner.componentEnabled(id)
    }

    private companion object {
        val EMPTY_MORPH_WEIGHTS = FloatArray(0)
    }
}
