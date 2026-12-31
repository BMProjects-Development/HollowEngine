package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import org.lwjgl.opengl.GL33.*
import org.lwjgl.opengl.GL44.GL_TEXTURE_BUFFER_BINDING

/** Bindings shared by skinning, morphing and transform feedback consumers. */
internal class SkinningState {
    private val active = glGetInteger(GL_ACTIVE_TEXTURE)
    private val buffer = glGetInteger(GL_TEXTURE_BUFFER_BINDING)
    private val feedback = glGetInteger(GL_TRANSFORM_FEEDBACK_BUFFER_BINDING)
    private val outputs = IntArray(3) { glGetIntegeri(GL_TRANSFORM_FEEDBACK_BUFFER_BINDING, it) }
    private val starts = LongArray(outputs.size) { if (outputs[it] == 0) 0L else glGetInteger64i(GL_TRANSFORM_FEEDBACK_BUFFER_START, it) }
    private val sizes = LongArray(outputs.size) { if (outputs[it] == 0) 0L else glGetInteger64i(GL_TRANSFORM_FEEDBACK_BUFFER_SIZE, it) }
    private val inputs = IntArray(5) {
        glActiveTexture(GL_TEXTURE0 + it)
        glGetInteger(GL_TEXTURE_BINDING_BUFFER)
    }

    init {
        glActiveTexture(active)
    }

    fun restore() {
        for (unit in inputs.indices) {
            glActiveTexture(GL_TEXTURE0 + unit)
            glBindTexture(GL_TEXTURE_BUFFER, inputs[unit])
        }
        glActiveTexture(active)
        glBindBuffer(GL_TEXTURE_BUFFER, buffer)
        for (i in outputs.indices) {
            if (sizes[i] > 0) glBindBufferRange(GL_TRANSFORM_FEEDBACK_BUFFER, i, outputs[i], starts[i], sizes[i])
            else glBindBufferBase(GL_TRANSFORM_FEEDBACK_BUFFER, i, outputs[i])
        }
        glBindBuffer(GL_TRANSFORM_FEEDBACK_BUFFER, feedback)
    }
}
