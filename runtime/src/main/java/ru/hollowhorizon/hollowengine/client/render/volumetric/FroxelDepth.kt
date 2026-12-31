package ru.hollowhorizon.hollowengine.client.render.volumetric

import org.lwjgl.opengl.GL33.*
import ru.hollowhorizon.hollowengine.client.render.FrameStorage
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.shaderSource

/** Each filter footprint supplies a far visibility limit and a near receiver for the extra interval. */
internal class FroxelDepth : AutoCloseable {
    private val storage = FrameStorage.Entry(::dispose)
    private var width = 0
    private var height = 0
    private var framebuffer = 0
    private var tiles = 0
    private var limits = 0
    val bytes get() = width.toLong() * height * 4 * Float.SIZE_BYTES

    fun reduce(grid: FroxelGrid, source: Int): Int {
        if (source <= 0 || !grid.canReduceDepth) return 0
        storage.touch()
        glActiveTexture(GL_TEXTURE0)
        if (width != grid.x || height != grid.y) {
            dispose()
            width = grid.x
            height = grid.y
            framebuffer = glGenFramebuffers()
            tiles = allocate()
            limits = allocate()
        }
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer)
        glViewport(0, 0, width, height)
        pass("depth_tiles", "he_SceneDepth", source, tiles) {
            glUniform2i(it["he_GridSize"], width, height)
        }
        pass("depth_limit", "he_Tiles", tiles, limits) {
            it.matrix("he_FogUnproject", grid.inverse)
            it.vector("he_FogDepth", grid.params)
        }
        return limits
    }

    private inline fun pass(name: String, sampler: String, input: Int, output: Int, setup: (VolumeProgram) -> Unit) {
        val program = VolumePrograms.builtin(name) {
            val source = shaderSource("volumetric/$name.glsl")
            val layer = if (name == "depth_limit") shaderSource("volumetric/depth.glsl") else ""
            VolumeProgram("$source\n$layer", geometry = null)
        }
        glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, output, 0)
        glBindTexture(GL_TEXTURE_2D, input)
        program.use()
        glUniform1i(program[sampler], 0)
        setup(program)
        glDrawArrays(GL_TRIANGLES, 0, 3)
    }

    private fun allocate(): Int {
        val id = glGenTextures()
        glBindTexture(GL_TEXTURE_2D, id)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RG32F, width, height, 0, GL_RG, GL_FLOAT, 0L)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST)
        return id
    }

    private fun dispose() {
        if (framebuffer != 0) glDeleteFramebuffers(framebuffer)
        if (tiles != 0) glDeleteTextures(tiles)
        if (limits != 0) glDeleteTextures(limits)
        framebuffer = 0
        tiles = 0
        limits = 0
        width = 0
        height = 0
    }

    override fun close() {
        storage.forget()
        dispose()
    }
}
