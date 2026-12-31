package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import org.joml.Matrix4f

/** Reused by the template after every queue reading this view has flushed. */
class MeshInstanceStream internal constructor(count: Int, val placement: Matrix4f) {
    internal var readers = 0
    internal var emitter: Any? = null
    var count = count
        private set
    private val capacity = Integer.highestOneBit((count - 1).coerceAtLeast(1)) * 2
    val transforms = FloatArray(capacity * StaticInstance.MATRIX_FLOATS)
    val colors = FloatArray(capacity * 4)
    val uv = FloatArray(capacity * 4)
    val lights = IntArray(capacity)

    internal fun hasWindow(index: Int): Boolean {
        val at = index * 4
        return uv[at] != 0f || uv[at + 1] != 0f || uv[at + 2] != 1f || uv[at + 3] != 1f
    }

    internal fun acquire(size: Int, base: Matrix4f): MeshInstanceStream {
        if (readers != 0 || size > capacity) return MeshInstanceStream(size, base)
        count = size
        placement.set(base)
        return this
    }
}
