package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import com.mojang.blaze3d.systems.RenderSystem
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.internal.packedLight
import ru.hollowhorizon.hollowengine.client.models.internal.utils.VboWrapper
import ru.hollowhorizon.hollowengine.client.models.internal.utils.toFloatBuffer
import ru.hollowhorizon.hollowengine.client.utils.InstancingEntityInfo
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderBindings
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper
import java.nio.FloatBuffer

/**
 * Draws a standalone primitive. [GpuDeformer] supplies the animated vertex attributes when needed.
 */
class PipelineRenderer(private val primitive: Primitive) : InstancedGeometry() {
    private var vao = -1

    private var posBuffer: VboWrapper? = null
    private var norBuffer: VboWrapper? = null
    private var tanBuffer: VboWrapper? = null
    private var uvBuffer: VboWrapper? = null
    private var midBuffer: VboWrapper? = null
    private var indexBuffer: VboWrapper? = null

    private var deformer: GpuDeformer? = null

    fun init() {
        val previousVao = GL33.glGetInteger(GL33.GL_VERTEX_ARRAY_BINDING)
        val previousArrayBuffer = GL33.glGetInteger(GL33.GL_ARRAY_BUFFER_BINDING)
        try {
            vao = GL33.glGenVertexArrays()
            GL33.glBindVertexArray(vao)

            initVertexBuffers()
            if (primitive.isDynamic) {
                deformer = GpuDeformer(primitive).also {
                    it.init(dstPos = posBuffer!!.id, dstNor = norBuffer!!.id, dstTan = tanBuffer!!.id)
                }
                GL33.glBindVertexArray(vao)
            }

            initCommonBuffers()
        } finally {
            GL33.glBindVertexArray(previousVao)
            GL33.glBindBuffer(GL33.GL_ARRAY_BUFFER, previousArrayBuffer)
        }
    }

    private fun initVertexBuffers() {
        posBuffer = vertexBuffer(0, 3) { primitive.positions?.toFloatBuffer(3) { v, b -> b.put(v.x).put(v.y).put(v.z) } }
        norBuffer = vertexBuffer(5, 3) { primitive.normals?.toFloatBuffer(3) { v, b -> b.put(v.x).put(v.y).put(v.z) } }
        tanBuffer = vertexBuffer(TANGENT_LOCATION, 4) {
            primitive.tangents?.toFloatBuffer(4) { v, b -> b.put(v.x).put(v.y).put(v.z).put(v.w) }
        }
    }

    private inline fun vertexBuffer(location: Int, size: Int, data: () -> FloatBuffer?): VboWrapper =
        VboWrapper.createArrayBuffer().apply {
            if (primitive.isDynamic) {
                allocate(primitive.positionsCount / 3 * size * Float.SIZE_BYTES.toLong(), GL33.GL_DYNAMIC_COPY)
                bindFloatAttribute(location, size)
            } else {
                data()?.let {
                    uploadData(it)
                    bindFloatAttribute(location, size)
                }
            }
        }

    private fun initCommonBuffers() {
        primitive.texCoords?.let { uvs ->
            uvBuffer = VboWrapper.createArrayBuffer().apply {
                val data = uvs.toFloatBuffer(2) { v, b -> b.put(v.x).put(v.y) }
                uploadData(data)
                GL33.glVertexAttribPointer(2, 2, GL33.GL_FLOAT, false, 0, 0)
                GL33.glEnableVertexAttribArray(2)
            }
        }

        primitive.midCoords?.let { midCoords ->
            midBuffer = VboWrapper.createArrayBuffer().apply {
                val data = midCoords.toFloatBuffer(2) { v, b -> b.put(v.x).put(v.y) }
                uploadData(data)
                bindFloatAttribute(MID_TEX_COORD_LOCATION, 2)
            }
        }

        primitive.indices?.let { indices ->
            indexBuffer = VboWrapper.createElementBuffer().apply {
                val buffer = BufferUtils.createIntBuffer(indices.size)
                buffer.put(indices)
                buffer.flip()
                uploadData(buffer)
            }
        }
    }

    private fun bindFloatAttribute(location: Int, size: Int) {
        if (location == -1) return
        GL33.glVertexAttribPointer(location, size, GL33.GL_FLOAT, false, 0, 0)
        GL33.glEnableVertexAttribArray(location)
    }

    internal val instancePart = run {
        val count = primitive.indices?.size ?: primitive.positionsCount / 3
        val slot = StaticSlot(0, primitive, 0, 0, 0, count, 0)
        StaticPart(this, primitive.material, listOf(slot), 0, count)
    }

    override val indexed get() = indexBuffer != null
    internal override fun fixedVao() = vao

    internal override fun restoreUv() {
        uvBuffer?.bind()
        bindFloatAttribute(FIXED_UV_LOCATION, 2)
    }

    internal override fun pointVertices(inputs: ShaderBindings) {
        fun point(buffer: VboWrapper?, name: String, size: Int) {
            if (buffer == null) return
            buffer.bind()
            bindFloatAttribute(inputs.attributeLocation(name), size)
        }
        point(posBuffer, "Position", 3)
        point(norBuffer, "Normal", 3)
        point(uvBuffer, "UV0", 2)
        point(midBuffer, "mc_midTexCoord", 2)
        point(tanBuffer, "at_tangent", 4)
        indexBuffer?.bind()
    }

    internal fun deform(pose: MeshPose) {
        deformer?.compute(pose)
    }

    internal fun draw(draw: ModelDraw) {
        val shader = RenderSystem.getShader() ?: return
        draw.material.bind(shader, COLOR_LOCATION)
        val packedLight = draw.material.packedLight(draw.light)
        GL33.glVertexAttribI2i(3, draw.overlay and FFFF, draw.overlay shr 16 and FFFF)
        GL33.glVertexAttribI2i(4, packedLight and FFFF, packedLight shr 16 and FFFF)
        setEntityInfo(draw.entity)

        RenderSystem.glBindVertexArray(vao)

        indexBuffer?.bind()

        shader.MODEL_VIEW_MATRIX?.set(draw.modelView)
        shader.MODEL_VIEW_MATRIX?.upload()
        shader.getUniform("NormalMat")?.let {
            it.set(draw.normal)
            it.upload()
        }

        val count = primitive.indices?.size ?: (primitive.positionsCount / 3)
        if (indexBuffer != null) {
            GL33.glDrawElements(GL33.GL_TRIANGLES, count, GL33.GL_UNSIGNED_INT, 0L)
        } else {
            GL33.glDrawArrays(GL33.GL_TRIANGLES, 0, count)
        }

        GL33.glBindVertexArray(0)
    }

    private fun setEntityInfo(info: InstancingEntityInfo) {
        if (ENTITY_LOCATION == -1) return
        GL33.glVertexAttribI3i(ENTITY_LOCATION, info.entity, info.blockEntity, info.item)
    }

    fun destroy() {
        clearBindings()
        GL33.glDeleteVertexArrays(vao)
        posBuffer?.delete()
        norBuffer?.delete()
        tanBuffer?.delete()
        uvBuffer?.delete()
        midBuffer?.delete()
        indexBuffer?.delete()
        deformer?.destroy()
    }

    private companion object {
        const val FFFF = '￿'.code
        const val COLOR_LOCATION = 1
        val TANGENT_LOCATION = IrisHelper.entityAttributeLocation("at_tangent")
        val MID_TEX_COORD_LOCATION = IrisHelper.entityAttributeLocation("mc_midTexCoord")
        val ENTITY_LOCATION = IrisHelper.entityAttributeLocation("iris_Entity")
    }
}
