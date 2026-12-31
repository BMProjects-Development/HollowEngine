package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import com.mojang.blaze3d.systems.RenderSystem
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.internal.utils.VboWrapper
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.SLOT_ATTRIBUTE
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderBindings
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper
import ru.hollowhorizon.hollowengine.common.utils.math.Vec2f
import java.nio.FloatBuffer
import java.nio.IntBuffer

/** One unskinned primitive on one node of a model, as it sits in [StaticGeometry]. */
class StaticSlot(
    val node: Int,
    val primitive: Primitive,
    val index: Int,
    val local: Int,
    val firstIndex: Int,
    val indexCount: Int,
    val partIndex: Int,
    internal val firstVertex: Int = 0,
    internal val uv: Array<Vec2f>? = primitive.texCoords ?: primitive.texturedSurface?.uv,
)

/** The slots a model gives one material: one range of indices, drawn by one call for every instance. */
class StaticPart internal constructor(
    private val resolveGeometry: () -> InstancedGeometry,
    val material: PbrMaterial,
    val slots: List<StaticSlot>,
    val firstIndex: Int,
    val indexCount: Int,
) {
    constructor(
        geometry: InstancedGeometry, material: PbrMaterial, slots: List<StaticSlot>, firstIndex: Int, indexCount: Int,
    ) : this({ geometry }, material, slots, firstIndex, indexCount)

    val geometry get() = resolveGeometry()
}

/**
 * The unskinned primitives of a model merged into one buffer, so that all instances of the model draw them at once.
 *
 * Every vertex stays in the space of its node and carries the index of its slot; the matrix of each slot of each
 * instance comes from [StaticInstanceData]. Slots are grouped into [parts] by the material the model gives them.
 */
class StaticGeometry private constructor(model: Model) : InstancedGeometry() {
    val slots: List<StaticSlot>
    val parts: List<StaticPart>

    private val slotsByNode = HashMap<SlotKey, StaticSlot>()
    private val vertices = VboWrapper.createArrayBuffer()
    private val indices = VboWrapper.createElementBuffer()

    private var fixedVao = -1

    init {
        val entries = model.nodes.flatMap { node ->
            node.mesh?.primitives.orEmpty().filter { !it.isDynamic }.map { node.index to it }
        }
        entries.forEach { (_, primitive) -> primitive.prepareGeometry() }

        val vertexCount = entries.sumOf { (_, primitive) -> primitive.positions?.size ?: 0 }
        val indexCount = entries.sumOf { (_, primitive) -> primitive.elementCount() }
        val vertexData = BufferUtils.createFloatBuffer(vertexCount * FLOATS_PER_VERTEX)
        val indexData = BufferUtils.createIntBuffer(indexCount)

        val allSlots = ArrayList<StaticSlot>()
        val allParts = ArrayList<StaticPart>()
        var baseVertex = 0
        entries.groupBy { (_, primitive) -> primitive.material }.forEach { (material, group) ->
            val partFirstIndex = indexData.position()
            val partSlots = group.mapIndexed { local, (node, primitive) ->
                val firstIndex = indexData.position()
                primitive.putVertices(vertexData, local)
                val firstVertex = baseVertex
                primitive.putIndices(indexData, firstVertex)
                baseVertex += primitive.positions?.size ?: 0
                StaticSlot(node, primitive, allSlots.size, local, firstIndex, indexData.position() - firstIndex, allParts.size, firstVertex)
                    .also { allSlots += it; slotsByNode[SlotKey(node, primitive)] = it }
            }
            allParts += StaticPart(this, material, partSlots, partFirstIndex, indexData.position() - partFirstIndex)
        }
        slots = allSlots
        parts = allParts
        entries.forEach { (_, primitive) -> primitive.releaseCpu() }

        vertexData.flip()
        indexData.flip()
        vertices.uploadData(vertexData)
        indices.uploadData(indexData, bindingTarget = GL33.GL_ARRAY_BUFFER)
    }

    /** The slot of [primitive] on the node [node] of the model, or null when it is drawn on its own. */
    fun slotOf(node: Int, primitive: Primitive): StaticSlot? = slotsByNode[SlotKey(node, primitive)]

    internal override fun pointVertices(inputs: ShaderBindings) {
        vertices.bind()
        fun attribute(name: String, size: Int, offset: Int) =
            pointTo(inputs.attributeLocation(name), size, offset)
        attribute("Position", 3, POSITION_OFFSET)
        attribute("Normal", 3, NORMAL_OFFSET)
        attribute("UV0", 2, UV_OFFSET)
        attribute("mc_midTexCoord", 2, MID_OFFSET)
        attribute("at_tangent", 4, TANGENT_OFFSET)
        pointTo(inputs.attributeLocation(SLOT_ATTRIBUTE), 1, SLOT_OFFSET)
        indices.bind()
    }

    /** Attributes at the locations a vanilla or Iris entity shader is linked with, for [drawEach]. */
    internal override fun fixedVao(): Int {
        if (fixedVao != -1) return fixedVao
        val previousVao = GL33.glGetInteger(GL33.GL_VERTEX_ARRAY_BINDING)
        fixedVao = GL33.glGenVertexArrays()
        GL33.glBindVertexArray(fixedVao)
        vertices.bind()
        pointTo(FIXED_POSITION_LOCATION, 3, POSITION_OFFSET)
        pointTo(FIXED_NORMAL_LOCATION, 3, NORMAL_OFFSET)
        pointTo(FIXED_UV_LOCATION, 2, UV_OFFSET)
        pointTo(MID_TEX_COORD_LOCATION, 2, MID_OFFSET)
        pointTo(TANGENT_LOCATION, 4, TANGENT_OFFSET)
        indices.bind()
        GL33.glBindVertexArray(previousVao)
        return fixedVao
    }

    internal override fun restoreUv() {
        vertices.bind()
        pointTo(FIXED_UV_LOCATION, 2, UV_OFFSET)
    }

    private fun pointTo(location: Int, size: Int, offset: Int) {
        if (location == -1) return
        GL33.glVertexAttribPointer(location, size, GL33.GL_FLOAT, false, STRIDE_BYTES, offset.toLong())
        GL33.glEnableVertexAttribArray(location)
    }

    fun destroy() {
        clearBindings()
        if (fixedVao != -1) GL33.glDeleteVertexArrays(fixedVao)
        fixedVao = -1
        vertices.delete()
        indices.delete()
    }

    private data class SlotKey(val node: Int, val primitive: Primitive)

    companion object {
        private const val FLOATS_PER_VERTEX = 15
        private const val STRIDE_BYTES = FLOATS_PER_VERTEX * Float.SIZE_BYTES
        private const val POSITION_OFFSET = 0
        private const val NORMAL_OFFSET = 3 * Float.SIZE_BYTES
        private const val UV_OFFSET = 6 * Float.SIZE_BYTES
        private const val MID_OFFSET = 8 * Float.SIZE_BYTES
        private const val TANGENT_OFFSET = 10 * Float.SIZE_BYTES
        private const val SLOT_OFFSET = 14 * Float.SIZE_BYTES

        private const val FIXED_POSITION_LOCATION = 0
        private const val FIXED_NORMAL_LOCATION = 5
        private val TANGENT_LOCATION = IrisHelper.entityAttributeLocation("at_tangent")
        private val MID_TEX_COORD_LOCATION = IrisHelper.entityAttributeLocation("mc_midTexCoord")

        /** Merges the unskinned primitives of [model]; null when it has none. Uploads, so on the render thread only. */
        fun of(model: Model): StaticGeometry? {
            RenderSystem.assertOnRenderThread()
            val hasStatic = model.nodes.any { node -> node.mesh?.primitives.orEmpty().any { !it.isDynamic } }
            return if (hasStatic) StaticGeometry(model) else null
        }

        /** Forgets the vertex arrays made for shader programs, after the programs were replaced. */
    }
}

private fun Primitive.elementCount(): Int = indices?.size ?: (positions?.size ?: 0)

private fun Primitive.putVertices(data: FloatBuffer, slot: Int) {
    val positions = positions ?: return
    val normals = normals
    val uvs = texCoords
    val mids = midCoords
    val tangents = tangents
    for (i in positions.indices) {
        val position = positions[i]
        data.put(position.x).put(position.y).put(position.z)
        normals?.get(i)?.let { data.put(it.x).put(it.y).put(it.z) } ?: data.put(0f).put(1f).put(0f)
        uvs?.get(i)?.let { data.put(it.x).put(it.y) } ?: data.put(0f).put(0f)
        mids?.get(i)?.let { data.put(it.x).put(it.y) } ?: data.put(0f).put(0f)
        tangents?.get(i)?.let { data.put(it.x).put(it.y).put(it.z).put(it.w) } ?: data.put(1f).put(0f).put(0f).put(1f)
        data.put(slot.toFloat())
    }
}

private fun Primitive.putIndices(data: IntBuffer, baseVertex: Int) {
    val count = positions?.size ?: 0
    val indices = indices
    if (indices == null) {
        for (i in 0 until count) data.put(baseVertex + i)
    } else {
        indices.forEach { data.put(baseVertex + it) }
    }
}
