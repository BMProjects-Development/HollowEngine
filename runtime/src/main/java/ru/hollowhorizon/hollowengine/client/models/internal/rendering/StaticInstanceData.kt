package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import com.mojang.blaze3d.platform.GlStateManager
import net.minecraft.client.renderer.ShaderInstance
import org.joml.Matrix3f
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL33
import org.lwjgl.opengl.GL44
import ru.hollowhorizon.hollowengine.client.models.internal.utils.VboWrapper
import java.nio.FloatBuffer
import java.nio.IntBuffer

/**
 * The per-instance data of an instanced draw of [StaticGeometry], shared by every draw and filled again for each.
 *
 * The matrices go to a buffer texture. Each instance starts with [HEADER_TEXELS] texels, the four columns of its
 * model-view matrix and the three of its normal matrix, followed by [SLOT_TEXELS] texels per slot, the matrix of the
 * slot's node; the vertex shader puts the two together. Overlay, light and entity ids go to plain instanced attributes.
 */
internal object StaticInstanceData {
    const val HEADER_TEXELS = 7
    const val SLOT_TEXELS = 4
    private const val HEADER_FLOATS = HEADER_TEXELS * 4
    private const val INTS_PER_INSTANCE = 7
    private const val ATTRIBUTE_STRIDE = INTS_PER_INSTANCE * Int.SIZE_BYTES

    private val transforms by lazy { VboWrapper.createTextureBuffer() }
    private val attributes by lazy { VboWrapper.createArrayBuffer() }
    private val transformTexture by lazy { GL33.glGenTextures() }
    private val texelLimit by lazy { GL33.glGetInteger(GL33.GL_MAX_TEXTURE_BUFFER_SIZE) }

    private var floats: FloatBuffer = BufferUtils.createFloatBuffer(HEADER_FLOATS * 64)
    private var ints: IntBuffer = BufferUtils.createIntBuffer(INTS_PER_INSTANCE * 16)
    private val normal = Matrix3f()

    /** One RGBA32F texel is four floats. The staging buffer also has a signed byte-size limit. */
    fun batchLimit(slots: Int, texels: Int = texelLimit): Int {
        val stride = HEADER_TEXELS + SLOT_TEXELS.toLong() * slots
        val stagingLimit = Int.MAX_VALUE / (4 * Float.SIZE_BYTES)
        return (minOf(stagingLimit, texels) / stride).toInt()
    }

    fun upload(
        part: StaticPart, instances: List<StaticInstance>, layout: InstancedShaderLayoutMode,
        first: Int, count: Int,
    ) {
        val slotFloats = part.slots.size * StaticInstance.MATRIX_FLOATS
        floats = ensure(floats, count * (HEADER_FLOATS + slotFloats))
        ints = ensure(ints, count * INTS_PER_INSTANCE)

        for (index in first until first + count) {
            val instance = instances[index]
            instance.modelView.get(floats)
            floats.position(floats.position() + StaticInstance.MATRIX_FLOATS)
            instance.baseNormal(layout, normal)
            floats.put(normal.m00()).put(normal.m01()).put(normal.m02()).put(0f)
            floats.put(normal.m10()).put(normal.m11()).put(normal.m12()).put(0f)
            floats.put(normal.m20()).put(normal.m21()).put(normal.m22()).put(0f)
            floats.put(instance.slotMatrices, 0, slotFloats)
            ints.put(instance.overlay and FFFF).put(instance.overlay shr 16 and FFFF)
            ints.put(instance.light and FFFF).put(instance.light shr 16 and FFFF)
            ints.put(instance.entityInfo.entity).put(instance.entityInfo.blockEntity).put(instance.entityInfo.item)
        }
        floats.flip()
        ints.flip()

        transforms.uploadData(floats, GL33.GL_STREAM_DRAW)
        attributes.uploadData(ints, GL33.GL_STREAM_DRAW)
    }

    /** Points the instanced attributes [shader] declares at the shared buffer; called while a vertex array is built. */
    fun pointInstanceAttributes(shader: ShaderInstance) {
        attributes.bind()
        pointInts(firstAttributeLocation(shader, "InstanceUV1", "iris_UV1"), 2, 0)
        pointInts(firstAttributeLocation(shader, "InstanceUV2", "iris_UV2"), 2, 2)
        pointInts(GL33.glGetAttribLocation(shader.id, "iris_Entity"), 3, 4)
        pointInts(GL33.glGetAttribLocation(shader.id, "mc_Entity"), 3, 4)
    }

    /** A buffer texture stays attached as its storage is replaced for each batch. */
    inline fun withTransforms(inputs: InstancingInputs, draw: () -> Unit) {
        val unit = GL33.GL_TEXTURE0 + inputs.textureUnit
        val previousBuffer = GL33.glGetInteger(GL44.GL_TEXTURE_BUFFER_BINDING)
        GL33.glActiveTexture(unit)
        val previousTexture = GL33.glGetInteger(GL33.GL_TEXTURE_BINDING_BUFFER)
        try {
            transforms.bind()
            GL33.glBindTexture(GL33.GL_TEXTURE_BUFFER, transformTexture)
            GL33.glTexBuffer(GL33.GL_TEXTURE_BUFFER, GL33.GL_RGBA32F, transforms.id)
            GL33.glActiveTexture(GlStateManager._getActiveTexture())
            GL33.glUniform1i(inputs.transforms, inputs.textureUnit)
            draw()
        } finally {
            GL33.glActiveTexture(unit)
            GL33.glBindTexture(GL33.GL_TEXTURE_BUFFER, previousTexture)
            GL33.glBindBuffer(GL33.GL_TEXTURE_BUFFER, previousBuffer)
            GL33.glActiveTexture(GlStateManager._getActiveTexture())
        }
    }

    private fun pointInts(location: Int, size: Int, offset: Int) {
        if (location == -1) return
        GL33.glVertexAttribIPointer(location, size, GL33.GL_INT, ATTRIBUTE_STRIDE, offset * Int.SIZE_BYTES.toLong())
        GL33.glEnableVertexAttribArray(location)
        GL33.glVertexAttribDivisor(location, 1)
    }

    private fun ensure(buffer: FloatBuffer, size: Int): FloatBuffer =
        if (buffer.capacity() >= size) buffer.clear()
        else BufferUtils.createFloatBuffer(minOf(Integer.highestOneBit(size - 1) * 2, Int.MAX_VALUE / Float.SIZE_BYTES))

    private fun ensure(buffer: IntBuffer, size: Int): IntBuffer =
        if (buffer.capacity() >= size) buffer.clear() else BufferUtils.createIntBuffer(Integer.highestOneBit(size) * 2)

    private const val FFFF = '￿'.code
}
