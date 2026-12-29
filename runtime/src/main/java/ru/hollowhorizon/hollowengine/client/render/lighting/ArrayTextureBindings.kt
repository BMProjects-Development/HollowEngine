package ru.hollowhorizon.hollowengine.client.render.lighting

import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL33.*

/** Programs in a view can assign the same unit to different arrays. Save the host state once per unit. */
internal class ArrayTextureBindings {
    private var slots = IntArray(0)
    private var size = 0

    fun bind(unit: Int, texture: Int) {
        if (texture == 0) return
        glActiveTexture(GL_TEXTURE0 + unit)
        val samplers = GL.getCapabilities().let { it.OpenGL33 || it.GL_ARB_sampler_objects }
        var offset = 0
        while (offset < size && slots[offset] != unit) offset += STRIDE
        if (offset == size) {
            if (size == slots.size) slots = slots.copyOf(maxOf(4 * STRIDE, size * 2))
            slots[offset] = unit
            slots[offset + 1] = glGetInteger(GL_TEXTURE_BINDING_2D_ARRAY)
            slots[offset + 2] = if (samplers) glGetInteger(GL_SAMPLER_BINDING) else 0
            size += STRIDE
        }
        slots[offset + 3] = texture
        if (samplers) glBindSampler(unit, 0)
        glBindTexture(GL_TEXTURE_2D_ARRAY, texture)
    }

    fun restore() {
        if (size == 0) return
        val active = glGetInteger(GL_ACTIVE_TEXTURE)
        for (i in 0 until size step STRIDE) {
            val unit = slots[i]
            glActiveTexture(GL_TEXTURE0 + unit)
            if (glGetInteger(GL_TEXTURE_BINDING_2D_ARRAY) == slots[i + 3]) {
                glBindTexture(GL_TEXTURE_2D_ARRAY, slots[i + 1])
                if (slots[i + 2] != 0 && glGetInteger(GL_SAMPLER_BINDING) == 0) glBindSampler(unit, slots[i + 2])
            }
        }
        size = 0
        glActiveTexture(active)
    }

    private companion object {
        const val STRIDE = 4
    }
}
