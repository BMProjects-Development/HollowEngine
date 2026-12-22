package ru.hollowhorizon.hollowengine.client.shadergraph

import org.lwjgl.opengl.GL32.*

/**
 * Global client parameters shared by materials, post effects and previews. Each index corresponds
 * to one std140 float4 in Slang's he.values. Script writes do not require a GL context.
 */
object ShaderGraphConstants {
    const val COUNT = 64
    internal const val BLOCK = "block_HEGraphConstants_0"
    internal class Snapshot(val values: FloatArray)

    @Volatile
    internal var snapshot = Snapshot(FloatArray(COUNT * 4))
        private set

    @JvmStatic
    @Synchronized
    fun set(slot: Int, x: Float, y: Float = 0f, z: Float = 0f, w: Float = 0f) {
        require(slot in 0 until COUNT) { "Invalid Slang constant slot: $slot" }
        val offset = slot * 4
        val old = snapshot.values
        if (old[offset] == x && old[offset + 1] == y && old[offset + 2] == z && old[offset + 3] == w) return
        val next = old.copyOf()
        next[offset] = x
        next[offset + 1] = y
        next[offset + 2] = z
        next[offset + 3] = w
        snapshot = Snapshot(next)
    }

    @JvmStatic
    fun clear(slot: Int) = set(slot, 0f)
}

/** A program owns its UBO. Preserve indexed ranges as well as the generic binding used by Iris. */
internal class GraphConstantBuffer private constructor(private val binding: Int) : AutoCloseable {
    private val buffer = glGenBuffers()
    private var uploaded: ShaderGraphConstants.Snapshot? = null
    private var previous = -1
    private var offset = 0L
    private var size = 0L

    fun bind() {
        val current = ShaderGraphConstants.snapshot
        if (previous != -1 && uploaded === current) return
        val generic = glGetInteger(GL_UNIFORM_BUFFER_BINDING)
        if (previous == -1) {
            previous = glGetIntegeri(GL_UNIFORM_BUFFER_BINDING, binding)
            if (previous != 0) {
                offset = glGetInteger64i(GL_UNIFORM_BUFFER_START, binding)
                size = glGetInteger64i(GL_UNIFORM_BUFFER_SIZE, binding)
            }
        }
        try {
            if (uploaded !== current) {
                glBindBuffer(GL_UNIFORM_BUFFER, buffer)
                glBufferData(GL_UNIFORM_BUFFER, current.values, GL_DYNAMIC_DRAW)
                uploaded = current
            }
            glBindBufferBase(GL_UNIFORM_BUFFER, binding, buffer)
        } finally {
            glBindBuffer(GL_UNIFORM_BUFFER, generic)
        }
    }

    fun restore() {
        if (previous == -1) return
        val generic = glGetInteger(GL_UNIFORM_BUFFER_BINDING)
        if (previous != 0 && size > 0) glBindBufferRange(GL_UNIFORM_BUFFER, binding, previous, offset, size)
        else glBindBufferBase(GL_UNIFORM_BUFFER, binding, previous)
        glBindBuffer(GL_UNIFORM_BUFFER, generic)
        previous = -1
    }

    override fun close() {
        restore()
        glDeleteBuffers(buffer)
    }

    companion object {
        fun create(program: Int): GraphConstantBuffer? {
            val block = glGetUniformBlockIndex(program, ShaderGraphConstants.BLOCK)
            if (block == GL_INVALID_INDEX) return null
            val binding = glGetInteger(GL_MAX_UNIFORM_BUFFER_BINDINGS) - 1
            glUniformBlockBinding(program, block, binding)
            return GraphConstantBuffer(binding)
        }
    }
}
