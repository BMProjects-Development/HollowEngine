package ru.hollowhorizon.hollowengine.client.models.internal

import ru.hollowhorizon.hollowengine.client.models.internal.rendering.PipelineRenderer
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.StaticGeometry
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.StaticPart
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.StaticSlot
import ru.hollowhorizon.hollowengine.client.models.internal.utils.GeometryUtils
import ru.hollowhorizon.hollowengine.client.render.volumetric.geometry.DeformationBounds
import ru.hollowhorizon.hollowengine.client.render.volumetric.geometry.isClosedMesh
import ru.hollowhorizon.hollowengine.common.utils.math.*

class Primitive(
    var positions: Array<Vec3f>? = null,
    var normals: Array<Vec3f>? = null,
    var texCoords: Array<Vec2f>? = null,
    var midCoords: Array<Vec2f>? = null,
    var tangents: Array<Vec4f>? = null,
    var joints: Array<Vec4i>? = null,
    var jointWeights: Array<Vec4f>? = null,
    val indices: IntArray? = null,
    val material: PbrMaterial,
    val morphTargets: List<Map<String, FloatArray>> = listOf(),
    var weights: FloatArray = FloatArray(morphTargets.size) { 0f },
    var additionalSkinWeights: Array<List<SkinInfluence>>? = null,
    retainSurface: Boolean = true,
) {
    val hasSkinning = joints != null && jointWeights != null
    val positionsCount: Int = (positions?.size ?: 0) * 3
    var jointCount = 0
    internal val texturedSurface = if (retainSurface && positions != null && texCoords != null) {
        TexturedMeshSurface(positions!!, texCoords!!, joints, jointWeights, additionalSkinWeights)
    } else null
    internal val supportsExtrusion: Boolean get() = texturedSurface != null && positionsCount > 0
    internal val isClosed by lazy(LazyThreadSafetyMode.NONE) {
        val points = positions ?: texturedSurface?.positions
        points != null && isClosedMesh(points, indices)
    }
    internal val deformationBounds by lazy(LazyThreadSafetyMode.NONE) { DeformationBounds.of(this) }

    /**
     * Whether the vertices move on their own, by skinning or morph targets. Such a primitive is drawn by itself;
     * the others of a model are merged into its [StaticGeometry].
     */
    val isDynamic: Boolean get() = hasSkinning || morphTargets.isNotEmpty()

    val localBounds: Bounds3f? = computeBounds()

    private var renderer: PipelineRenderer? = null

    /** A stable batch key shared by meshes and particle streams, even before a draw needs GPU buffers. */
    internal val instancePart by lazy(LazyThreadSafetyMode.NONE) {
        val count = indices?.size ?: positionsCount / 3
        val slot = StaticSlot(0, this, 0, 0, 0, count, 0)
        StaticPart(::standaloneRenderer, material, listOf(slot), 0, count)
    }

    /** Fills in what the loader left out and drawing needs: normals, centers of the UV rectangles and tangents. */
    fun prepareGeometry() {
        if (normals == null && positions != null) {
            normals = GeometryUtils.recalculateNormals(indices, positions!!)
        }
        if (midCoords == null && texCoords != null) {
            midCoords = GeometryUtils.recalculateMidCoords(indices, texCoords!!)
        }
        if (tangents == null && positions != null && texCoords != null && normals != null) {
            tangents = GeometryUtils.recalculateTangents(indices, positions!!, texCoords!!, normals!!)
        }
    }

    internal fun standaloneRenderer(): PipelineRenderer {
        renderer?.let { return it }
        prepareGeometry()
        val next = PipelineRenderer(this)
        try {
            next.init()
        } catch (error: Exception) {
            next.destroy()
            throw error
        }
        renderer = next
        releaseCpu()
        return next
    }

    fun destroy() {
        renderer?.destroy()
    }

    /** Drops the vertex data once the GPU has its own copy. */
    fun releaseCpu() {
        if (texturedSurface == null) {
            isClosed
            if (hasSkinning) deformationBounds
        }
        positions = null
        normals = null
        texCoords = null
        midCoords = null
        tangents = null
        joints = null
        jointWeights = null
        additionalSkinWeights = null
    }

    private fun computeBounds(): Bounds3f? {
        val pos = positions ?: return null
        if (pos.isEmpty()) return null
        val builder = BoundsBuilder()
        pos.forEach(builder::include)
        return builder.build()
    }
}
