package ru.hollowhorizon.hollowengine.client.models.internal.v2

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.internal.SkinPose
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.MeshInstanceStream
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.StaticInstance
import ru.hollowhorizon.hollowengine.common.models.MaterialInstance
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshSource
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
    private val materialSource: MeshSurface? = null,
    private val customSkinMatrices: ((MeshSurface) -> Array<Mat4f>)? = null,
    internal val sharedSlot: AssetSlot? = null,
) {
    class AssetSlot internal constructor(val model: Model, val nodeIndex: Int)

    private var stretchScale: Vec3f? = null
    private var stretchedMatrix: MutableMat4f? = null
    private var suppressedBy: MutableSet<Any>? = null
    internal var image: ResourceLocation? = null
    private var imageSource: PbrMaterial? = null
    private var withImage: PbrMaterial? = null
    private var cachedImage: ResourceLocation? = null

    private val mesh: Mesh? get() = meshId?.let { owner.component(it) as? Mesh }
    internal val geometry get() = mesh?.geometry
    internal val layerCount: Int get() = materialSource?.layerCount ?: mesh?.layers?.size ?: 0
    internal val externalMaterial: Boolean get() =
        (mesh?.material as? MaterialRef.Instance)?.target?.node?.isExternal == true

    internal fun materialAt(pass: Int): PbrMaterial? {
        if (pass == 0) return material
        if (materialSource != null) return materialSource.materialAt(pass)
        val source = mesh ?: return null
        val layer = source.layers.getOrNull(pass - 1) ?: return null
        return source.resolvePass(defaultMaterial, layer, pass)
    }

    private data class LocalPass(val surface: MeshSurface, val pass: Int)

    /** Only explicit instance references combine different primitives into one volume. */
    internal fun volumeGroup(pass: Int): Any {
        if (materialSource != null) return materialSource.volumeGroup(pass)
        val source = mesh ?: return LocalPass(this, pass)
        val ref = if (pass == 0) source.material else source.layers[pass - 1]
        return source.instanceEntry(ref)?.data as? MaterialInstance ?: LocalPass(this, pass)
    }

    val material: PbrMaterial
        get() {
            materialSource?.let { return it.material }
            val base = mesh?.resolveMaterial(defaultMaterial) ?: defaultMaterial
            val texture = image ?: return base
            if (imageSource !== base || cachedImage != texture) {
                withImage = base.withTexture(ModelTexture.of(texture))
                imageSource = base
                cachedImage = texture
            }
            return checkNotNull(withImage)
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

    val isVisible: Boolean get() = owner.isActive && isInstanceVisible

    /** Templates have inactive owners, but the same mesh modifiers and visibility rules. */
    internal val isInstanceVisible: Boolean
        get() = owner.branchEnabled && owner.isVisible && suppressedBy.isNullOrEmpty() && isMeshBindingEnabled()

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

    /** Apply the same mesh-local scale as [matrix] after composing the complete particle path. */
    internal fun applyStretch(stream: MeshInstanceStream) {
        val scale = stretchScale ?: return
        val data = stream.transforms
        for (index in 0 until stream.count) {
            val base = index * StaticInstance.MATRIX_FLOATS
            for (row in 0..3) {
                data[base + row] *= scale.x
                data[base + 4 + row] *= scale.y
                data[base + 8 + row] *= scale.z
            }
        }
    }

    fun skinMatrices(): Array<Mat4f> {
        customSkinMatrices?.let { return it(this) }
        materialSource?.let { return it.skinMatrices() }
        val pose = skinPose ?: checkNotNull((owner.source as NodeDefinition).skin).pose().also { skinPose = it }
        return pose.compute(matrix, poseNodes())
    }

    private fun isMeshBindingEnabled(): Boolean {
        val id = meshId ?: return true
        return owner.component(id) == null || owner.componentEnabled(id)
    }

    internal companion object {
        private val EMPTY_MORPH_WEIGHTS = FloatArray(0)

        /** External meshes share the asset's static VBO. Without an armature, skinning preserves bind-space vertices. */
        fun external(model: Model, source: MeshSource.Asset, owner: SceneObject, id: UUID): MeshSurface? {
            val node = model.nodes.firstOrNull {
                if (source.node.isBlank()) it.mesh?.primitives?.isNotEmpty() == true
                else (it.name ?: "Node_${it.index}") == source.node
            } ?: return null
            val primitive = node.mesh?.primitives?.getOrNull(source.primitive) ?: return null
            val bindPose = if (primitive.hasSkinning) Array(primitive.jointCount) { Mat4f.IDENTITY } else null
            return MeshSurface(
                primitive, owner, primitive.material, ::emptyMap, id,
                customSkinMatrices = bindPose?.let { pose -> { _ -> pose } },
                sharedSlot = if (primitive.isDynamic) null else AssetSlot(model, node.index),
            )
        }
    }
}
