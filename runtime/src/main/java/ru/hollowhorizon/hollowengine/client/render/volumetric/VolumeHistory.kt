package ru.hollowhorizon.hollowengine.client.render.volumetric

import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector3d
import org.joml.Vector3dc
import org.joml.Vector3f
import org.lwjgl.opengl.GL33.*
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.render.FrameStorage
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLightFrame
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.shaderSource

/** Keep translations in double precision until the camera origins have been subtracted. */
internal class FroxelCamera(
    val frame: Long, val grid: FroxelGrid, eye: Vector3dc, view: Matrix4fc,
    val revision: Long, val pack: Boolean,
) {
    private val origin = Vector3d(eye)
    private val basis = Matrix4f(view)
    val projection = Matrix4f(grid.projection)

    fun accepts(previous: FroxelCamera): Boolean =
        frame == previous.frame + 1 && revision == previous.revision && pack == previous.pack &&
                grid.sameResolution(previous.grid) && grid.params.w == previous.grid.params.w

    fun toPrevious(previous: FroxelCamera): Matrix4f {
        val delta = origin.sub(previous.origin, Vector3d())
        return Matrix4f(previous.basis).translate(delta.x.toFloat(), delta.y.toFloat(), delta.z.toFloat())
            .mul(basis.invertAffine(Matrix4f()))
    }
}

/** Per-view scattering and extinction on the regular grid, including cells visible through neighboring rays. */
internal class VolumeHistory : AutoCloseable {
    private class Field {
        var id = 0
        private var width = 0
        private var height = 0
        private var depth = 0
        var left = 0
        var bottom = 0
        var first = 0
        var w = 0
        var h = 0
        var d = 0
        val bytes get() = width.toLong() * height * depth * 8

        fun fit(grid: FroxelGrid, bounds: FroxelBounds) {
            left = bounds.left
            bottom = bounds.bottom
            first = grid.firstLayer
            w = bounds.right - left
            h = bounds.top - bottom
            d = grid.layerLimit - first - 1
            if (w <= width && h <= height && d <= depth) return
            fun capacity(request: Int, limit: Int, quantum: Int) =
                minOf(limit, ((request + quantum - 1) / quantum) * quantum)
            if (id != 0) glDeleteTextures(id)
            width = maxOf(width, capacity(w, grid.x, 32))
            height = maxOf(height, capacity(h, grid.y, 32))
            depth = maxOf(depth, capacity(d, grid.z, 8))
            glActiveTexture(GL_TEXTURE0)
            id = allocateVolume(width, height, depth)
        }

        fun release() {
            if (id != 0) glDeleteTextures(id)
            id = 0
            width = 0
            height = 0
            depth = 0
        }
    }

    private var front = Field()
    private var back = Field()
    private var previous: FroxelCamera? = null
    private var current: FroxelCamera? = null
    private var transform: Matrix4f? = null
    private val storage = FrameStorage.Entry(::release)
    val bytes get() = front.bytes + back.bytes

    fun prepare(frame: SceneLightFrame, grid: FroxelGrid, pack: Boolean) {
        storage.touch()
        val camera = FroxelCamera(TickHandler.renderFrame, grid, frame.eye, frame.viewMatrix, VolumePrograms.revision, pack)
        current = camera
        val old = previous
        transform = null
        if (old == null) return
        if (!grid.sameResolution(old.grid)) {
            front.release()
            back.release()
            return
        }
        if (!camera.accepts(old)) return
        val toPrevious = camera.toPrevious(old)
        if (!toPrevious.isFinite) return
        transform = toPrevious
        grid.previousClip.set(old.projection).mul(toPrevious)
        VolumeSampling.phase(camera.frame, grid.jitter)
    }

    fun resolve(targets: VolumeTargets, bounds: FroxelBounds, limits: Int) {
        val camera = checkNotNull(current)
        val grid = camera.grid
        val pass = VolumePrograms.builtin("reproject") {
            val common = shaderSource("volumetric/grid.glsl")
            val shader = shaderSource("volumetric/reproject.glsl")
            VolumeProgram("#version 330 core\n$common\n$shader")
        }
        back.fit(grid, bounds)
        targets.target(back.id)
        glViewport(0, 0, back.w, back.h)
        glDisable(GL_SCISSOR_TEST)
        glDisablei(GL_BLEND, 0)
        pass.use()
        pass.vector("he_Z", grid.params)
        pass.matrix("he_RayMatrix", grid.viewRay)
        glUniform2f(pass["he_Viewport"], grid.x.toFloat(), grid.y.toFloat())
        glUniform3i(pass["he_Crop"], back.left, back.bottom, back.first)
        glUniform1i(pass["he_First"], back.first)
        glActiveTexture(GL_TEXTURE0)
        glBindSampler(0, 0)
        glBindTexture(GL_TEXTURE_3D, targets.cells)
        glUniform1i(pass["he_Current"], 0)
        glActiveTexture(GL_TEXTURE1)
        glBindSampler(1, 0)
        glBindTexture(GL_TEXTURE_2D, limits)
        glUniform1i(pass["he_DepthLimit"], 1)
        glUniform1i(pass["he_TestDepth"], if (limits != 0) 1 else 0)
        glActiveTexture(GL_TEXTURE2)
        glBindSampler(2, 0)
        glBindTexture(GL_TEXTURE_3D, front.id)
        glUniform1i(pass["he_Previous"], 2)
        val matrix = transform
        glUniform1i(pass["he_Reuse"], if (matrix != null) 1 else 0)
        if (matrix != null) {
            val old = checkNotNull(previous)
            pass.matrix("he_ToPrevious", matrix)
            pass.matrix("he_PreviousProjection", old.projection)
            pass.vector("he_PreviousZ", old.grid.params)
            val eye = old.grid.viewRay.getTranslation(Vector3f())
            glUniform3f(pass["he_PreviousEye"], eye.x, eye.y, eye.z)
            glUniform3f(pass["he_Origin"], front.left.toFloat(), front.bottom.toFloat(), front.first.toFloat())
            glUniform3f(pass["he_Size"], front.w.toFloat(), front.h.toFloat(), front.d.toFloat())
        }
        glDrawArraysInstanced(GL_TRIANGLES, 0, 3, back.d)
        glViewport(0, 0, grid.x, grid.y)
        val old = front
        front = back
        back = old
        previous = camera
        current = null
    }

    fun bindFiltered(pass: VolumeProgram) {
        glActiveTexture(GL_TEXTURE2)
        glBindSampler(2, 0)
        glBindTexture(GL_TEXTURE_3D, front.id)
        glUniform3i(pass["he_Origin"], front.left, front.bottom, front.first)
        glUniform3i(pass["he_Size"], front.w, front.h, front.d)
    }

    private fun release() {
        front.release()
        back.release()
        previous = null
        current = null
        transform = null
    }

    override fun close() {
        storage.forget()
        release()
    }
}
