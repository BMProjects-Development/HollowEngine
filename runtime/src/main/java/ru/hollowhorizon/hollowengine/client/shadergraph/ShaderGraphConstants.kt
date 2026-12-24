package ru.hollowhorizon.hollowengine.client.shadergraph

import org.lwjgl.opengl.GL32.*
import java.util.concurrent.atomic.AtomicReference

/** Script callbacks can run outside the render thread. Publish all four components together. */
object ShaderGraphConstants {
    internal const val BLOCK = "block_HEGraphConstants_0"
    private data class Value(val x: Float, val y: Float, val z: Float, val w: Float)
    internal class Snapshot private constructor(private val entries: Map<String, Value>) {
        constructor() : this(emptyMap())

        fun with(name: String, x: Float, y: Float, z: Float, w: Float): Snapshot {
            val value = Value(x, y, z, w).takeUnless { x == 0f && y == 0f && z == 0f && w == 0f }
            if (entries[name] == value) return this
            return Snapshot(if (value == null) entries - name else entries + (name to value))
        }

        fun pack(names: List<String>): FloatArray {
            val result = FloatArray(names.size * 4)
            names.forEachIndexed { index, name ->
                val value = entries[name] ?: return@forEachIndexed
                result[index * 4] = value.x
                result[index * 4 + 1] = value.y
                result[index * 4 + 2] = value.z
                result[index * 4 + 3] = value.w
            }
            return result
        }
    }

    private val current = AtomicReference(Snapshot())
    internal val snapshot: Snapshot get() = current.get()

    @JvmStatic
    fun set(name: String, x: Float, y: Float = 0f, z: Float = 0f, w: Float = 0f) {
        require(slangIdentifier.matches(name)) { "Invalid Slang constant name: $name" }
        current.updateAndGet { it.with(name, x, y, z, w) }
    }

    @JvmStatic
    fun clear(name: String) = set(name, 0f)
}

/** The graph declares its own std140 layout, shared by both stages. */
internal fun constantDeclarations(names: Collection<String>) = buildString {
    if (names.isEmpty()) return@buildString
    appendLine("struct HEGraphConstants {")
    names.forEach { appendLine("    float4 $it;") }
    appendLine("};")
    appendLine("ConstantBuffer<HEGraphConstants> he;")
}

/** A program owns its UBO. Preserve indexed ranges as well as the generic binding used by Iris. */
internal class GraphConstantBuffer private constructor(private val binding: Int, private val names: List<String>) : AutoCloseable {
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
        if (uploaded !== current) {
            val data = current.pack(names)
            glBindBuffer(GL_UNIFORM_BUFFER, buffer)
            glBufferData(GL_UNIFORM_BUFFER, data, GL_DYNAMIC_DRAW)
            uploaded = current
        }
        glBindBufferBase(GL_UNIFORM_BUFFER, binding, buffer)
        glBindBuffer(GL_UNIFORM_BUFFER, generic)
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
        fun create(program: Int, names: List<String>): GraphConstantBuffer? {
            val block = glGetUniformBlockIndex(program, ShaderGraphConstants.BLOCK)
            if (block == GL_INVALID_INDEX) return null
            val bytes = glGetActiveUniformBlocki(program, block, GL_UNIFORM_BLOCK_DATA_SIZE)
            require(bytes == names.size * 16) { "Unexpected graph constant layout: $bytes bytes for ${names.size} fields" }
            val binding = glGetInteger(GL_MAX_UNIFORM_BUFFER_BINDINGS) - 1
            glUniformBlockBinding(program, block, binding)
            return GraphConstantBuffer(binding, names)
        }
    }
}
