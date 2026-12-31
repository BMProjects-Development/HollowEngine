package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import org.joml.Matrix4f
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.models.internal.v2.MeshSurface
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.shadergraph.canonical
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.common.models.DEFAULT_MODEL_MATERIAL
import ru.hollowhorizon.hollowengine.common.models.MaterialInstance
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f

/** Test the primitive's local box using exactly the transforms that the vertex shader will receive. */
internal class ModelFrustum {
    private val clip = Matrix4f()
    private val node = Matrix4f()
    private val combined = Matrix4f()

    fun set(projection: Matrix4fc, modelView: Matrix4fc) {
        clip.set(projection).mul(modelView)
    }

    /** Test only the undeformed bounds. Each pass handles vertex offsets and volumes separately. */
    fun boundsVisible(surface: MeshSurface, sceneToView: Matrix4fc): Boolean {
        if (surface.primitive.isDynamic) return true
        val bounds = surface.primitive.localBounds ?: return true
        return visible(bounds, surface.matrix.copyTo(node), sceneToView)
    }

    /** A merged draw can be skipped only when every participating slot misses this view. */
    fun anyVisible(part: StaticPart, slots: KeptSlots, sceneToView: Matrix4fc): Boolean {
        if (slots.material.hasVertexOffset) return true
        for (slot in part.slots) {
            if (!slots.drawn[slot.local]) continue
            val bounds = slot.primitive.localBounds ?: return true
            node.set(slots.matrices, slot.local * StaticInstance.MATRIX_FLOATS)
            if (visible(bounds, node, sceneToView)) return true
        }
        return false
    }

    private fun visible(bounds: Bounds3f, transform: Matrix4fc, sceneToView: Matrix4fc): Boolean {
        combined.set(clip).mul(sceneToView).mul(transform)
        val lo = bounds.min
        val hi = bounds.max
        return combined.testAab(lo.x, lo.y, lo.z, hi.x, hi.y, hi.z)
    }
}

/** Only vertex displacement can move a shadow caster outside the scene bounds. */
internal enum class MeshExtent { BOUNDED, VOLUME, DISPLACED }

internal fun Scene.meshExtent(includeVolumes: Boolean): MeshExtent {
    val displaced = ShaderMaterials.displaced
    val volumetric = if (includeVolumes) ShaderMaterials.volumetric else emptySet()
    if (displaced.isEmpty() && volumetric.isEmpty()) return MeshExtent.BOUNDED
    var extent = MeshExtent.BOUNDED
    for ((owner, id) in activeBindings(Mesh::class)) {
        val mesh = owner.component(id) as? Mesh ?: continue
        for (pass in 0..mesh.layers.size) {
            val ref = if (pass == 0) mesh.material else mesh.layers[pass - 1]
            val path = when (ref) {
                MaterialRef.Default -> DEFAULT_MODEL_MATERIAL
                is MaterialRef.Resource -> ref.id
                is MaterialRef.Inline -> ref.material.graph
                is MaterialRef.Instance -> ref.target.resolve<MaterialInstance>(owner)
                    ?.takeIf { it.owner.componentEnabled(it.componentId) }?.material?.graph
                    ?: if (pass == 0) DEFAULT_MODEL_MATERIAL else continue
            }
            val graph = canonical(path)
            if (graph in displaced) return MeshExtent.DISPLACED
            if (graph in volumetric) extent = MeshExtent.VOLUME
        }
    }
    return extent
}
