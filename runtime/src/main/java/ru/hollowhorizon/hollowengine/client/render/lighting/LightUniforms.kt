package ru.hollowhorizon.hollowengine.client.render.lighting

import org.joml.Matrix4fc
import org.joml.Vector3f
import org.joml.Vector3fc
import org.joml.Vector4f
import org.lwjgl.BufferUtils
import org.lwjgl.opengl.GL20
import ru.hollowhorizon.hollowengine.client.render.lighting.patches.*
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderPatchScope
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderInput
import java.nio.FloatBuffer

internal const val MAX_LOCAL_LIGHTS = 32

internal fun ShaderPatchScope.localLights(): Array<ShaderInput> {
    val count = uniform<Int>(LIGHT_COUNT)
    val positions = uniform<Vector4f>(LIGHT_POSITION_RADIUS, MAX_LOCAL_LIGHTS)
    val directions = uniform<Vector4f>(LIGHT_DIRECTION_INNER, MAX_LOCAL_LIGHTS)
    val colors = uniform<Vector4f>(LIGHT_COLOR_OUTER, MAX_LOCAL_LIGHTS)
    onLink { bindings ->
        LightUniforms.upload(bindings[count], bindings[positions], bindings[directions], bindings[colors])
    }
    return arrayOf(count, positions, directions, colors)
}

internal class LightVectors(val capacity: Int) {
    val positions: FloatBuffer = BufferUtils.createFloatBuffer(capacity * 4)
    val directions: FloatBuffer = BufferUtils.createFloatBuffer(capacity * 4)
    val colors: FloatBuffer = BufferUtils.createFloatBuffer(capacity * 4)
    private val vector = Vector3f()

    fun pack(lights: List<SceneLight>, view: Matrix4fc) {
        positions.clear()
        directions.clear()
        colors.clear()
        for (index in 0 until minOf(capacity, lights.size)) {
            val light = lights[index]
            positions.put(view.transformPosition(light.position, vector), light.range)
            val direction = if (light.isSpot) view.transformDirection(light.direction, vector).normalize() else vector.zero()
            directions.put(direction, light.innerCos)
            colors.put(vector.set(light.color).mul(light.intensity), light.outerCos)
        }
        positions.flip()
        directions.flip()
        colors.flip()
    }

    private fun FloatBuffer.put(v: Vector3fc, w: Float) {
        put(v.x()).put(v.y()).put(v.z()).put(w)
    }
}

/** Program locations are resolved once per link. All programs of a camera share the packed data. */
private object LightUniforms {
    private val packed = LightVectors(MAX_LOCAL_LIGHTS)
    private var revision = Long.MIN_VALUE

    fun upload(count: Int, positions: Int, directions: Int, colors: Int): Runnable {
        var uploaded = Long.MIN_VALUE
        return Runnable {
            val frame = SceneLights.revision
            if (uploaded == frame) return@Runnable
            val lights = SceneLights.current
            val size = minOf(packed.capacity, lights.size)
            GL20.glUniform1i(count, size)
            if (size > 0) {
                if (revision != frame) {
                    packed.pack(lights, SceneLights.viewMatrix)
                    revision = frame
                }
                GL20.glUniform4fv(positions, packed.positions)
                GL20.glUniform4fv(directions, packed.directions)
                GL20.glUniform4fv(colors, packed.colors)
            }
            uploaded = frame
        }
    }
}
