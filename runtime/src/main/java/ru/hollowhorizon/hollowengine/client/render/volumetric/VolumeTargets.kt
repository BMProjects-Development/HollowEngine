package ru.hollowhorizon.hollowengine.client.render.volumetric

import org.lwjgl.opengl.GL42.*
import org.lwjgl.opengl.GL43.glDispatchCompute
import ru.hollowhorizon.hollowengine.client.render.FrameStorage
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.shaderSource

/** One volume grid per view. Unions and raster prefix scans share a scratch texture. */
internal class VolumeTargets : AutoCloseable {
    private val storage = FrameStorage.Entry(::dispose)
    private val scratch = FrameStorage.Entry(::releaseScratch)
    private var width = 0
    private var height = 0
    private var layers = 0
    private var framebuffer = 0
    var cells = 0
        private set
    private var temporary = 0
    private var nearest = 0
    private val black = FloatArray(4)
    private val far = floatArrayOf(1f)
    private var scratchWidth = 0
    private var scratchHeight = 0
    private var scratchLayers = 0
    val bytes get() = width.toLong() * height * layers * 8 +
            scratchWidth.toLong() * scratchHeight * scratchLayers * (if (nearest != 0) 12 else 8)

    fun begin(grid: FroxelGrid) {
        storage.touch()
        glActiveTexture(GL_TEXTURE0)
        if (grid.x != width || grid.y != height || grid.layers != layers) {
            dispose()
            width = grid.x
            height = grid.y
            layers = grid.layers
            framebuffer = glGenFramebuffers()
            cells = allocateVolume(width, height, layers)
        }
        glViewport(0, 0, width, height)
        target(cells)
        glDisable(GL_SCISSOR_TEST)
        glClearBufferfv(GL_COLOR, 0, black)
        glEnable(GL_SCISSOR_TEST)
        glEnablei(GL_BLEND, 0)
    }

    fun target(color: Int, depth: Int = 0) {
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer)
        glFramebufferTexture(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, color, 0)
        glFramebufferTexture(GL_DRAW_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, depth, 0)
        val status = glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER)
        check(status == GL_FRAMEBUFFER_COMPLETE) { "Incomplete froxel framebuffer ($status)" }
    }

    private fun ensureScratch(w: Int, h: Int, z: Int, depth: Boolean) {
        scratch.touch()
        glActiveTexture(GL_TEXTURE0)
        if (scratchWidth < w || scratchHeight < h || scratchLayers < z) {
            val newWidth = maxOf(scratchWidth, bucket(w, width))
            val newHeight = maxOf(scratchHeight, bucket(h, height))
            val newLayers = maxOf(scratchLayers, bucket(z, layers))
            releaseScratch()
            scratchWidth = newWidth
            scratchHeight = newHeight
            scratchLayers = newLayers
            temporary = allocateVolume(newWidth, newHeight, newLayers)
        }
        if (depth && nearest == 0) nearest = allocateVolume(scratchWidth, scratchHeight, scratchLayers, depth = true)
    }

    fun beginUnion(grid: FroxelGrid, area: FroxelBounds) {
        val w = area.right - area.left
        val h = area.top - area.bottom
        ensureScratch(w, h, grid.end(area) - grid.start(area), depth = true)
        target(temporary, nearest)
        glViewport(-area.left, -area.bottom, width, height)
        glDisablei(GL_BLEND, 0)
        glDepthMask(true)
        glEnable(GL_DEPTH_TEST)
        glScissor(0, 0, w, h)
        glClearBufferfv(GL_DEPTH, 0, far)
        glClearBufferfv(GL_COLOR, 0, black)
    }

    fun endUnion(grid: FroxelGrid, area: FroxelBounds) {
        target(cells)
        glViewport(0, 0, width, height)
        glDepthMask(false)
        glDisable(GL_DEPTH_TEST)
        glEnablei(GL_BLEND, 0)
        val pass = VolumePrograms.builtin("union") { VolumeProgram("""
            #version 330 core
            flat in int he_Slice;
            uniform sampler3D he_Cells;
            uniform ivec3 he_SourceOrigin;
            out vec4 result;
            void main() {
                ivec3 p = ivec3(ivec2(gl_FragCoord.xy), he_Slice) - he_SourceOrigin;
                result = texelFetch(he_Cells, p, 0);
            }
        """.trimIndent()) }
        bind(pass, temporary)
        glUniform3i(pass["he_SourceOrigin"], area.left, area.bottom, grid.start(area))
        pass.slices(grid, area)
    }

    private fun bind(pass: VolumeProgram, source: Int) {
        pass.use()
        glActiveTexture(GL_TEXTURE0)
        glBindSampler(0, 0)
        glBindTexture(GL_TEXTURE_3D, source)
        glUniform1i(pass["he_Cells"], 0)
    }

    var usedCompute = false
        private set

    fun integrate(grid: FroxelGrid, forceRaster: Boolean, limits: Int, history: VolumeHistory?): Int {
        glDisablei(GL_BLEND, 0)
        glDisable(GL_SCISSOR_TEST)
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, 0)
        val compute = if (forceRaster) null else VolumePrograms.compute("integrate")
        val pass = compute ?: VolumePrograms.builtin("scan") {
            val source = shaderSource("volumetric/integrate.glsl")
            VolumeProgram("#version 330 core\n" + source, "#version 330 core\n#define HE_SCAN_LAYERS\n" + source)
        }
        pass.use()
        glUniform2i(pass["he_Span"], grid.firstLayer, grid.layerLimit)
        glUniform1i(pass["he_MetadataLayer"], layers - 1)
        glUniform1f(pass["he_LastBoundary"], grid.z.toFloat())
        glUniform1i(pass["he_TestDepth"], if (limits != 0) 1 else 0)
        glUniform1i(pass["he_DepthLimit"], 1)
        glActiveTexture(GL_TEXTURE1)
        glBindSampler(1, 0)
        glBindTexture(GL_TEXTURE_2D, limits)
        history?.bindFiltered(pass)
        glUniform1i(pass["he_Filtered"], 2)
        glUniform1i(pass["he_Temporal"], if (history == null) 0 else 1)
        usedCompute = compute != null
        if (usedCompute) integrateColumns() else parallelScan(pass, grid)
        return cells
    }

    private fun integrateColumns() = withVolumeImage(0) {
        glBindImageTexture(0, cells, 0, true, 0, GL_READ_WRITE, GL_RGBA16F)
        glDispatchCompute((width + 7) / 8, (height + 7) / 8, 1)
        glMemoryBarrier(GL_TEXTURE_FETCH_BARRIER_BIT or GL_FRAMEBUFFER_BARRIER_BIT or GL_SHADER_IMAGE_ACCESS_BARRIER_BIT)
    }

    private fun parallelScan(pass: VolumeProgram, grid: FroxelGrid) {
        ensureScratch(width, height, layers, depth = false)
        val count = grid.layerLimit - grid.firstLayer
        glUniform1i(pass["he_First"], grid.firstLayer)

        var stride = 1
        do {
            target(temporary)
            bind(pass, cells)
            glUniform1i(pass["he_Stride"], stride)
            val instances = if (stride * 2 >= count) count + 1 else count
            glDrawArraysInstanced(GL_TRIANGLES, 0, 3, instances)
            val previous = cells
            cells = temporary
            temporary = previous
            stride *= 2
        } while (stride < count)
    }

    private fun releaseScratch() {
        if (temporary != 0) glDeleteTextures(temporary)
        if (nearest != 0) glDeleteTextures(nearest)
        temporary = 0
        nearest = 0
        scratchWidth = 0
        scratchHeight = 0
        scratchLayers = 0
    }

    private fun dispose() {
        releaseScratch()
        if (framebuffer != 0) glDeleteFramebuffers(framebuffer)
        if (cells != 0) glDeleteTextures(cells)
        cells = 0
        framebuffer = 0
        width = 0
        height = 0
        layers = 0
    }

    override fun close() {
        storage.forget()
        scratch.forget()
        dispose()
    }

    private fun bucket(size: Int, limit: Int): Int =
        minOf(limit, 1 shl (Int.SIZE_BITS - (size - 1).countLeadingZeroBits()))
}

internal fun allocateVolume(width: Int, height: Int, layers: Int, depth: Boolean = false): Int {
    val target = if (depth) GL_TEXTURE_2D_ARRAY else GL_TEXTURE_3D
    val id = glGenTextures()
    glBindTexture(target, id)
    glTexImage3D(target, 0, if (depth) GL_DEPTH_COMPONENT24 else GL_RGBA16F, width, height, layers, 0,
        if (depth) GL_DEPTH_COMPONENT else GL_RGBA, GL_FLOAT, 0L)
    val filter = if (depth) GL_NEAREST else GL_LINEAR
    glTexParameteri(target, GL_TEXTURE_MIN_FILTER, filter)
    glTexParameteri(target, GL_TEXTURE_MAG_FILTER, filter)
    glTexParameteri(target, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
    glTexParameteri(target, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
    glTexParameteri(target, GL_TEXTURE_WRAP_R, GL_CLAMP_TO_EDGE)
    return id
}

internal inline fun withVolumeImage(unit: Int, block: () -> Unit) {
    val previous = glGetIntegeri(GL_IMAGE_BINDING_NAME, unit)
    val level = glGetIntegeri(GL_IMAGE_BINDING_LEVEL, unit)
    val layered = glGetIntegeri(GL_IMAGE_BINDING_LAYERED, unit) == GL_TRUE
    val layer = glGetIntegeri(GL_IMAGE_BINDING_LAYER, unit)
    val access = glGetIntegeri(GL_IMAGE_BINDING_ACCESS, unit)
    val format = glGetIntegeri(GL_IMAGE_BINDING_FORMAT, unit)
    try {
        block()
    } finally {
        glBindImageTexture(unit, previous, level, layered, layer, access, format)
    }
}
