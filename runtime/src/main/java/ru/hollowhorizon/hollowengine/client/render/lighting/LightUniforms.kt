package ru.hollowhorizon.hollowengine.client.render.lighting

import org.joml.Matrix4f
import org.joml.Matrix3f
import org.joml.Vector3i
import org.joml.Vector3f
import org.joml.Vector4i
import org.lwjgl.opengl.GL33.*
import org.lwjgl.system.MemoryStack
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.render.lighting.patches.LIGHT_COUNT
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.LocalShadows
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.*

internal object LocalLightInputs {
    private inline fun <reified T : Any> uniform(name: String) = shaderParameter<T>(name, T::class, false, 1)
    private val count = uniform<Int>(LIGHT_COUNT)
    private val projection = uniform<Matrix4f>("he_ClusterProjection")
    private val dimensions = uniform<Vector4i>("he_ClusterGrid")
    private val depth = uniform<Vector3f>("he_ClusterDepth")
    private val global = uniform<Vector3i>("he_GlobalLights")
    private val shadowBasis = uniform<Matrix3f>("he_ShadowViewToWorld")
    private val shadowAtlas = ShadowArraySampler("he_ShadowAtlas")
    private val lights = BufferSampler("he_Lights", 3)
    private val cells = BufferSampler("he_Clusters", 2, BufferSampleType.UINT)
    val inputs = arrayOf<ShaderInput>(count, projection, dimensions, depth, global, lights, cells, shadowBasis, shadowAtlas)
    val resources = inputs.toList() + ShaderBinder(::link)

    private fun link(bindings: ShaderBindings): Runnable {
        val countLocation = bindings[count]
        val projectionLocation = bindings[projection]
        val gridLocation = bindings[dimensions]
        val depthLocation = bindings[depth]
        val globalLocation = bindings[global]
        val lightUnit = bindings.textureUnit(lights)
        val clusterUnit = bindings.textureUnit(cells)
        val shadowUnit = bindings.textureUnit(shadowAtlas)
        val basisLocation = bindings[shadowBasis]
        var uploaded = Long.MIN_VALUE

        return Runnable {
            if (LocalShadows.rendering) {
                glUniform1i(countLocation, 0)
                uploaded = Long.MIN_VALUE
                return@Runnable
            }
            val view = WorldViews.current
            val frame = view.sceneLights
            val buffers = frame?.buffers ?: view.lightBuffers
            buffers.bind(frame, lightUnit, clusterUnit, shadowUnit, bindings.maxBufferTexels)
            val revision = frame?.revision ?: 0L
            if (uploaded == revision) return@Runnable
            glUniform1i(countLocation, buffers.count)
            if (frame != null && buffers.count > 0) {
                val grid = buffers.grid
                glUniform4i(gridLocation, grid.nx, grid.ny, grid.nz, frame.debug.mode)
                glUniform3f(depthLocation, grid.zScale, grid.zBias, if (grid.logarithmic) 1f else 0f)
                glUniform3i(globalLocation, grid.globalOffset, grid.globalCount, buffers.shadowCount)
                MemoryStack.stackPush().use { stack ->
                    glUniformMatrix3fv(basisLocation, false, frame.viewToWorld.get(stack.mallocFloat(9)))
                    glUniformMatrix4fv(projectionLocation, false, frame.projection.get(stack.mallocFloat(16)))
                }
            }
            uploaded = revision
        }
    }
}

internal fun ShaderPatchScope.localLights(): Array<ShaderInput> {
    LocalLightInputs.resources.forEach(::resource)
    return LocalLightInputs.inputs
}
