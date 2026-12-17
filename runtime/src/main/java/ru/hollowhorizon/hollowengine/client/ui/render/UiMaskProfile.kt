package ru.hollowhorizon.hollowengine.client.ui.render

import com.mojang.blaze3d.platform.GlStateManager
import org.lwjgl.opengl.GL33.*
import ru.hollowhorizon.hollowengine.client.render.plainUnpack
import ru.hollowhorizon.hollowengine.client.ui.style.MaskStop
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect

/** A single row of RG32F texels. Equal positions keep their authored order. */
internal class UiMaskProfile : AutoCloseable {
    private var texture = 0
    private var previous: List<MaskStop> = emptyList()

    fun upload(stops: List<MaskStop>): Int {
        if (texture != 0 && previous == stops) return texture
        val data = pack(stops)
        val old = glGetInteger(GL_TEXTURE_BINDING_2D)
        try {
            plainUnpack {
                if (texture == 0) {
                    texture = glGenTextures()
                    glBindTexture(GL_TEXTURE_2D, texture)
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST)
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST)
                    glTexImage2D(GL_TEXTURE_2D, 0, GL_RG32F, UiFilterEffect.LinearMask.MAX_STOPS, 1, 0, GL_RG, GL_FLOAT, 0L)
                } else glBindTexture(GL_TEXTURE_2D, texture)
                glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, stops.size, 1, GL_RG, GL_FLOAT, data)
            }
            previous = stops.toList()
            return texture
        } finally {
            glBindTexture(GL_TEXTURE_2D, old)
        }
    }

    override fun close() {
        if (texture != 0) GlStateManager._deleteTexture(texture)
        texture = 0
        previous = emptyList()
    }

    companion object {
        internal fun pack(stops: List<MaskStop>): FloatArray {
            require(stops.size <= UiFilterEffect.LinearMask.MAX_STOPS)
            val data = FloatArray(stops.size * 2)
            stops.sortedBy { it.position }.forEachIndexed { index, stop ->
                data[2 * index] = stop.position
                data[2 * index + 1] = stop.alpha.coerceIn(0f, 1f)
            }
            return data
        }
    }
}
