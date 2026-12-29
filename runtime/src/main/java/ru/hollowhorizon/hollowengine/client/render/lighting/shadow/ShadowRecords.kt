package ru.hollowhorizon.hollowengine.client.render.lighting.shadow

import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLight
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLightFrame
import ru.hollowhorizon.hollowengine.common.utils.MutableColor
import java.nio.FloatBuffer

/** Only the shadowed prefix has extra records. Keep the three-texel format for unshadowed lights. */
internal class ShadowRecords {
    private val ordered = ArrayList<SceneLight>()
    private val color = MutableColor()
    private val position = Vector3f()
    var count = 0
        private set

    fun order(lights: List<SceneLight>, freeTexels: Int): List<SceneLight> {
        ordered.clear()
        count = 0
        val limit = freeTexels / STRIDE
        if (limit == 0) return lights
        for (light in lights) {
            if (light.shadow?.map != null) {
                ordered.add(light)
                if (ordered.size == limit) break
            }
        }
        count = ordered.size
        if (count == 0) return lights
        var assigned = 0
        for (light in lights) {
            if (assigned < count && light === ordered[assigned]) assigned++ else ordered.add(light)
        }
        return ordered
    }

    /** Header: view-space origin, tint, filter size and projection data. Four texels per cube face. */
    fun write(frame: SceneLightFrame, destination: FloatBuffer) {
        for (i in 0 until count) {
            val request = checkNotNull(ordered[i].shadow)
            val map = checkNotNull(request.map)
            val origin = map.origin
            val eye = frame.eye
            position.set((origin.x - eye.x()).toFloat(), (origin.y - eye.y()).toFloat(), (origin.z - eye.z()).toFloat())
            frame.viewMatrix.transformPosition(position)
            destination.put(position.x).put(position.y).put(position.z).put(map.range)
            request.settings.color.toLinear(color)
            val opacity = color.a.coerceIn(0f, 1f)
            fun tint(value: Float) = 1f - opacity * (1f - if (value.isFinite()) value.coerceIn(0f, 1f) else 0f)
            val radius = request.settings.sourceRadius.takeIf { it.isFinite() && it > 0f } ?: 0f
            destination.put(tint(color.r)).put(tint(color.g)).put(tint(color.b)).put(radius)
            val projection = map.faces.first().projection
            val size = map.resolution.toFloat()
            destination.put(size).put(map.faces.size.toFloat()).put(2f / (size * projection.m00())).put(-projection.m22())
            for (face in map.faces) {
                val tile = checkNotNull(face.tile)
                destination.put(tile.x.toFloat()).put(tile.y.toFloat()).put(tile.layer.toFloat()).put(projection.m32())
                val m = face.matrix
                destination.put(m.m00()).put(m.m10()).put(m.m20()).put(0f)
                destination.put(m.m01()).put(m.m11()).put(m.m21()).put(0f)
                destination.put(m.m03()).put(m.m13()).put(m.m23()).put(0f)
            }
            if (map.faces.size == 1) destination.position(destination.position() + 5 * 4 * 4)
        }
    }

    fun clear() {
        count = 0
        ordered.clear()
    }

    companion object {
        const val STRIDE = 3 + 6 * 4
    }
}
