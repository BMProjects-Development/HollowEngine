package ru.hollowhorizon.hollowengine.client.render.lighting

import org.joml.Matrix4fc
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.render.decals.AtlasRegion
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowRecords
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.ceil

/** Three texels per light, then the shadowed prefix's maps and a dense array of projection records. */
internal class LightRecords {
    private val shadows = ShadowRecords()
    private val vector = Vector3f()
    private var texels = 0
    val shadowCount get() = shadows.count
    val floatCount get() = (texels + shadowCount * ShadowRecords.STRIDE) * 4

    fun order(lights: List<SceneLight>, limit: Int): List<SceneLight> {
        val capacity = limit.coerceAtMost(Int.MAX_VALUE / (4 * Float.SIZE_BYTES))
        texels = 0
        var count = 0
        while (count < lights.size) {
            val stride = LIGHT + lights[count].projectionTexels
            if (stride > capacity - texels) break
            texels += stride
            count++
        }
        val visible = if (count < lights.size) lights.subList(0, count) else lights
        return shadows.order(visible, capacity - texels)
    }

    fun write(
        frame: SceneLightFrame, data: List<SceneLight>, destination: FloatBuffer,
        width: Int, height: Int, image: (ProjectorLens, Int, Int) -> AtlasRegion?,
    ) {
        val view = frame.viewMatrix
        val requests = if (texels == data.size * LIGHT) null else Requests(frame.projection, width, height)
        var projectionOffset = 0
        for (i in data.indices) {
            val source = data[i]
            source.record = i
            val pos = view.transformPosition(source.position, vector)
            destination.put(pos.x).put(pos.y).put(pos.z).put(source.range)
            var inner = source.innerCos
            var outer = source.outerCos
            val lens = source.projector
            if (lens != null) {
                checkNotNull(requests).include(lens, source, -pos.z)
                // Two exact 16-bit words in the unused cosines. Negative inner and nonnegative outer mark projectors.
                inner = -1f - (projectionOffset and 0xffff)
                outer = (projectionOffset ushr 16).toFloat()
                projectionOffset += source.projectionTexels
            }
            val axis = if (source.isSpot) view.transformDirection(source.direction, vector).normalize() else vector.zero()
            destination.put(axis.x).put(axis.y).put(axis.z).put(inner)
            val rgb = vector.set(source.color).mul(source.intensity)
            destination.put(rgb.x).put(rgb.y).put(rgb.z).put(outer)
        }
        shadows.write(frame, destination)
        if (requests == null) return

        requests.resolve(image)
        for (i in data.indices) {
            val light = data[i]
            val lens = light.projector ?: continue
            val window = light.projectorWindow
            val region = requests[lens]
            if (region == null) {
                repeat(light.projectionTexels * 4) { destination.put(0f) }
                continue
            }
            val ratio = lens.frameAspect(region.width, region.height)
            light.frameAspect = ratio
            writeAxes(view, light, lens.slopeY, ratio, region.hdr, destination)
            region.write(destination)
            if (window != null) destination.put(window.x()).put(window.y()).put(window.z()).put(window.w())
        }
    }

    /** A particle branch shares one image at the largest visible size, even if some lights were reordered. */
    private class Requests(projection: Matrix4fc, width: Int, height: Int) {
        private class Demand {
            var width = 1
            var height = 1
            var region: AtlasRegion? = null
        }

        private val demands = linkedMapOf<ProjectorLens, Demand>()
        private val perspective = projection.m33() == 0f
        private val pixels = maxOf(abs(projection.m00()) * width, abs(projection.m11()) * height)
        private val extent = maxOf(width, height, 1).toFloat()

        fun include(lens: ProjectorLens, light: SceneLight, depth: Float) {
            val distance = if (perspective) depth - light.range else 1f
            val span = if (distance > 0f) pixels * lens.slopeY * light.range / distance else extent
            val h = minOf(span, extent / maxOf(1f, lens.aspect))
            val window = light.projectorWindow
            val width = if (window == null) h * lens.aspect else h * lens.aspect / abs(window.z())
            val height = if (window == null) h else h / abs(window.w())
            val demand = demands.getOrPut(lens, ::Demand)
            demand.width = maxOf(demand.width, ceil(width).toInt())
            demand.height = maxOf(demand.height, ceil(height).toInt())
        }

        fun resolve(image: (ProjectorLens, Int, Int) -> AtlasRegion?) {
            for ((lens, demand) in demands) demand.region = image(lens, demand.width, demand.height)
        }

        operator fun get(lens: ProjectorLens): AtlasRegion? = demands.getValue(lens).region
    }

    /** Rows map a light-relative view vector to top-left image UV after division by axial depth. */
    private fun writeAxes(view: Matrix4fc, light: SceneLight, slopeY: Float, aspect: Float, hdr: Boolean, out: FloatBuffer) {
        val scale = 0.5f / slopeY
        view.transformDirection(light.projectorRight, vector).normalize().mul(scale / aspect)
        out.put(vector.x).put(vector.y).put(vector.z).put(if (hdr) 1f else 0f)
        light.direction.cross(light.projectorRight, vector)
        view.transformDirection(vector).normalize().mul(scale)
        out.put(vector.x).put(vector.y).put(vector.z).put(if (light.projectorWindow == null) 0f else 1f)
    }

    fun clear() {
        shadows.clear()
        texels = 0
    }

    private companion object {
        const val LIGHT = 3
        const val PROJECTOR = 4
        val SceneLight.projectionTexels get() = when {
            projector == null -> 0
            projectorWindow == null -> PROJECTOR
            else -> PROJECTOR + 1
        }
    }
}
