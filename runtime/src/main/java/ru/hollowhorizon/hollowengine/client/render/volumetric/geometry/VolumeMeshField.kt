package ru.hollowhorizon.hollowengine.client.render.volumetric.geometry

import org.lwjgl.opengl.GL33.*

internal fun allocateLayers(texture: Int, grid: FieldGrid, depth: Boolean = false) {
    glBindTexture(GL_TEXTURE_2D_ARRAY, texture)
    glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MIN_FILTER, GL_NEAREST)
    glTexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MAG_FILTER, GL_NEAREST)
    val internal = if (depth) GL_DEPTH_COMPONENT32F else GL_RGBA32F
    val format = if (depth) GL_DEPTH_COMPONENT else GL_RGBA
    glTexImage3D(GL_TEXTURE_2D_ARRAY, 0, internal, grid.x, grid.y, grid.z + 1, 0, format, GL_FLOAT, 0L)
}

/** The last layer stores the reduced local bounds. The other layers store nearest points and signed triangle IDs. */
internal class VolumeMeshField(val grid: FieldGrid) : AutoCloseable {
    val layers = glGenTextures()
    val buffer = glGenBuffers()
    val vertices = glGenTextures()
    private var capacity = 0
    var vertexCount = 0
        private set
    val bytes get() = grid.texels * 4 * Float.SIZE_BYTES + capacity.toLong() * STRIDE

    init {
        allocateLayers(layers, grid)
    }

    fun reserve(count: Int) {
        vertexCount = count
        if (count <= capacity) return
        glBindBuffer(GL_ARRAY_BUFFER, buffer)
        glBufferData(GL_ARRAY_BUFFER, count.toLong() * STRIDE, GL_DYNAMIC_COPY)
        glBindTexture(GL_TEXTURE_BUFFER, vertices)
        glTexBuffer(GL_TEXTURE_BUFFER, GL_RGBA32F, buffer)
        capacity = count
    }

    private var arrayUnit = -1
    private var vertexUnit = -1
    private var oldArray = 0
    private var oldSampler = 0
    private var oldBuffer = 0

    fun bind(program: Int, textureUnit: Int, vertexUnit: Int) {
        val active = glGetInteger(GL_ACTIVE_TEXTURE)
        this.arrayUnit = textureUnit
        this.vertexUnit = vertexUnit
        if (textureUnit >= 0) {
            glActiveTexture(GL_TEXTURE0 + textureUnit)
            oldArray = glGetInteger(GL_TEXTURE_BINDING_2D_ARRAY)
            oldSampler = glGetInteger(GL_SAMPLER_BINDING)
            glBindSampler(textureUnit, 0)
            glBindTexture(GL_TEXTURE_2D_ARRAY, layers)
            glUniform1i(glGetUniformLocation(program, "he_MeshField"), textureUnit)
        }
        if (vertexUnit >= 0) {
            glActiveTexture(GL_TEXTURE0 + vertexUnit)
            oldBuffer = glGetInteger(GL_TEXTURE_BINDING_BUFFER)
            glBindTexture(GL_TEXTURE_BUFFER, vertices)
            glUniform1i(glGetUniformLocation(program, "he_MeshVertices"), vertexUnit)
        }
        glActiveTexture(active)
    }

    fun unbind() {
        val active = glGetInteger(GL_ACTIVE_TEXTURE)
        if (vertexUnit >= 0) {
            glActiveTexture(GL_TEXTURE0 + vertexUnit)
            glBindTexture(GL_TEXTURE_BUFFER, oldBuffer)
            vertexUnit = -1
        }
        if (arrayUnit >= 0) {
            glActiveTexture(GL_TEXTURE0 + arrayUnit)
            glBindTexture(GL_TEXTURE_2D_ARRAY, oldArray)
            glBindSampler(arrayUnit, oldSampler)
            arrayUnit = -1
        }
        glActiveTexture(active)
    }

    override fun close() {
        glDeleteTextures(layers)
        glDeleteTextures(vertices)
        glDeleteBuffers(buffer)
    }

    companion object {
        const val STRIDE = 8 * Float.SIZE_BYTES
    }
}
