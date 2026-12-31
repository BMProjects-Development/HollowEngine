package ru.hollowhorizon.hollowengine.client.render.volumetric.geometry

import org.lwjgl.opengl.GL33.*
import ru.hollowhorizon.hollowengine.client.render.volumetric.volumeBlendEquation

/** Render-thread scratch space shared by meshes. No vertex or bounds data crosses back to the CPU. */
internal class MeshVoxelizer : AutoCloseable {
    private val vao = glGenVertexArrays()
    private val framebuffer = glGenFramebuffers()
    private val bounds = glGenTextures()
    private val depth = glGenTextures()
    private val parity = glGenTextures()
    private val temporary = glGenTextures()
    private val programs = mutableMapOf<String, MeshFieldProgram>()
    private var depthSize: FieldGrid? = null
    private var fillSize: FieldGrid? = null

    init {
        allocate2D(bounds, 2, 1, GL_RGBA32F, GL_RGBA, GL_FLOAT)
    }

    private fun program(name: String, layered: Boolean = false) =
        programs.getOrPut(name) { MeshFieldProgram(name, layered) }

    fun rasterize(field: VolumeMeshField, shell: Float, interior: Boolean, span: Float) {
        val grid = field.grid
        val flood = interior || grid.usePropagation(span, shell)
        glActiveTexture(GL_TEXTURE0)
        if (depthSize != grid) {
            allocateLayers(depth, grid, depth = true)
            depthSize = grid
        }
        if (flood && fillSize != grid) {
            allocate2D(parity, grid.x, grid.y, GL_RGBA32UI, GL_RGBA_INTEGER, GL_UNSIGNED_INT)
            allocateLayers(temporary, grid)
            fillSize = grid
        }
        glBindVertexArray(vao)
        glBindBuffer(GL_ARRAY_BUFFER, field.buffer)
        glVertexAttribPointer(0, 3, GL_FLOAT, false, VolumeMeshField.STRIDE, 0L)
        glEnableVertexAttribArray(0)
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer)
        try {
            reduceBounds(field, shell)
            glViewport(0, 0, grid.x, grid.y)
            if (flood) classify(field, interior)
            val startInScratch = flood && grid.jumpCount % 2 == 1
            val start = if (startInScratch) temporary else field.layers
            seed(field, if (flood) 0f else shell, start)
            if (flood) propagate(field, start)
            attach(bounds)
            glBindTexture(GL_TEXTURE_2D_ARRAY, field.layers)
            glCopyTexSubImage3D(GL_TEXTURE_2D_ARRAY, 0, 0, 0, grid.z, 0, 0, 2, 1)
        } finally {
            glFramebufferTexture(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, 0, 0)
            glFramebufferTexture(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, 0, 0)
            glBindBuffer(GL_ARRAY_BUFFER, 0)
            glDisableVertexAttribArray(0)
        }
    }

    private fun reduceBounds(field: VolumeMeshField, shell: Float) {
        attach(bounds)
        glViewport(0, 0, 2, 1)
        glClearBufferfv(GL_COLOR, 0, EMPTY_BOUNDS)
        volumeBlendEquation(GL_MAX, GL_MAX)
        glEnablei(GL_BLEND, 0)
        glEnable(GL_PROGRAM_POINT_SIZE)
        program("bounds").use(field.grid, shell)
        glDrawArraysInstanced(GL_POINTS, 0, field.vertexCount, 2)
        glDisablei(GL_BLEND, 0)
        glDisable(GL_PROGRAM_POINT_SIZE)
        glBindTexture(GL_TEXTURE_2D, bounds)
    }

    /** XOR one column mask per projected fragment. The rasterizer assigns shared edges to exactly one face. */
    private fun classify(field: VolumeMeshField, interior: Boolean) {
        attach(parity)
        glClearBufferuiv(GL_COLOR, 0, NO_CROSSINGS)
        if (!interior) return
        glEnable(GL_COLOR_LOGIC_OP)
        glLogicOp(GL_XOR)
        program("parity").use(field.grid)
        glDrawArrays(GL_TRIANGLES, 0, field.vertexCount)
        glDisable(GL_COLOR_LOGIC_OP)
    }

    private fun seed(field: VolumeMeshField, shell: Float, destination: Int) {
        glFramebufferTexture(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, depth, 0)
        attach(destination)
        glClearBufferfv(GL_COLOR, 0, EMPTY_CELL)
        glClearBufferfv(GL_DEPTH, 0, FAR_DEPTH)
        glEnable(GL_DEPTH_TEST)
        glActiveTexture(GL_TEXTURE1)
        glBindTexture(GL_TEXTURE_BUFFER, field.vertices)
        program("seed", layered = true).use(field.grid, shell)
        val batches = (field.grid.z + LAYERS_PER_BATCH - 1) / LAYERS_PER_BATCH
        glDrawArraysInstanced(GL_TRIANGLES, 0, field.vertexCount, batches)
        glDisable(GL_DEPTH_TEST)
        glFramebufferTexture(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, 0, 0)
    }

    private fun propagate(field: VolumeMeshField, start: Int) {
        val jump = program("jump", layered = true)
        jump.use(field.grid)
        glActiveTexture(GL_TEXTURE2)
        glBindTexture(GL_TEXTURE_2D, parity)
        glActiveTexture(GL_TEXTURE1)
        var source = start
        var distance = field.grid.firstJump
        while (distance > 0) {
            glBindTexture(GL_TEXTURE_2D_ARRAY, source)
            source = if (source == temporary) field.layers else temporary
            attach(source)
            jump.jump(distance)
            glDrawArraysInstanced(GL_TRIANGLES, 0, 3, field.grid.z)
            distance /= 2
        }
    }

    private fun allocate2D(id: Int, width: Int, height: Int, internal: Int, format: Int, type: Int) {
        glBindTexture(GL_TEXTURE_2D, id)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST)
        glTexImage2D(GL_TEXTURE_2D, 0, internal, width, height, 0, format, type, 0L)
    }

    private fun attach(id: Int) {
        glFramebufferTexture(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, id, 0)
        val status = glCheckFramebufferStatus(GL_FRAMEBUFFER)
        check(status == GL_FRAMEBUFFER_COMPLETE) { "Incomplete volume mesh framebuffer ($status)" }
    }

    override fun close() {
        programs.values.forEach(MeshFieldProgram::close)
        glDeleteFramebuffers(framebuffer)
        glDeleteVertexArrays(vao)
        glDeleteTextures(bounds)
        glDeleteTextures(depth)
        glDeleteTextures(parity)
        glDeleteTextures(temporary)
    }

    private companion object {
        val EMPTY_BOUNDS = FloatArray(4) { -Float.MAX_VALUE }
        val NO_CROSSINGS = IntArray(4)
        val EMPTY_CELL = FloatArray(4)
        val FAR_DEPTH = floatArrayOf(1f, 0f, 0f, 0f)
    }
}
