package ru.hollowhorizon.hollowengine.client.render.decals

import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector3f
import org.lwjgl.BufferUtils
import ru.hollowhorizon.hollowengine.client.render.cluster.ClusterGrid
import ru.hollowhorizon.hollowengine.client.render.cluster.ClusterVolume
import ru.hollowhorizon.hollowengine.client.render.cluster.ClusterVolumes
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLightFrame
import ru.hollowhorizon.hollowengine.client.textures.SceneTextures
import ru.hollowhorizon.hollowengine.common.utils.MutableColor
import java.nio.FloatBuffer
import java.nio.IntBuffer
import kotlin.math.abs
import kotlin.math.ceil

/** Support of an affine image of [-1,1]^3, including mirrored or sheared scene branches. */
internal class DecalVolume : ClusterVolume {
    override val center = Vector3f()
    val across = Vector3f()
    val along = Vector3f()
    val depth = Vector3f()
    override var radius = 0f
        private set

    fun set(cube: Matrix4fc) {
        cube.getTranslation(center)
        cube.getColumn(0, across)
        cube.getColumn(1, along)
        cube.getColumn(2, depth)
        radius = across.length() + along.length() + depth.length()
    }

    override fun support(x: Float, y: Float, z: Float) = center.dot(x, y, z) +
        abs(across.dot(x, y, z)) + abs(along.dot(x, y, z)) + abs(depth.dot(x, y, z))
}

/** Decals have their own grid density but share the two texture buffers with the light list. */
internal class DecalRecords : ClusterVolumes {
    private val boxes = ArrayList<DecalVolume>()
    override var size = 0
        private set
    var hasEmission = false
        private set
    override fun volume(index: Int) = boxes[index]
    val grid = ClusterGrid()
    var recordOffset = 0
        private set
    var cellOffset = 0
        private set

    private val matrix = Matrix4f()
    private val linearTint = MutableColor()
    private var data = BufferUtils.createFloatBuffer(0)
    private var cells = BufferUtils.createIntBuffer(0)

    fun clear() {
        size = 0
        hasEmission = false
    }

    fun prepare(
        frame: SceneLightFrame, width: Int, height: Int, limit: Int, lightData: FloatBuffer, lightCells: IntBuffer,
    ) {
        clear()
        if (frame.decals.isEmpty() || frame.studio) return
        recordOffset = lightData.remaining() / 4
        cellOffset = lightCells.remaining()
        val maximum = minOf(frame.decals.size, (limit - recordOffset) / STRIDE, limit - cellOffset - 2)
        if (maximum <= 0) return
        val floats = (recordOffset + maximum * STRIDE) * 4
        if (data.capacity() < floats) data = BufferUtils.createFloatBuffer(floats)
        data.clear()
        data.position(recordOffset * 4)
        val projection = frame.projection
        val pixels = maxOf(width * abs(projection.m00()), height * abs(projection.m11()))
        val atlas = frame.buffers.atlas
        for (decal in frame.decals) {
            if (size == maximum) break
            matrix.set(frame.viewMatrix).mul(decal.cube)
            if (!matrix.isFinite || matrix.determinant3x3() == 0f) continue
            if (boxes.size == size) boxes.add(DecalVolume())
            val box = boxes[size]
            box.set(matrix)
            val distance = if (projection.m33() != 0f) 1f else maxOf(-box.support(0f, 0f, 1f), 0f)
            val uv = decal.uv
            fun extent(axis: Vector3f, fraction: Float?): Int {
                val span = if (distance > 0f) pixels * axis.length() / distance else Float.POSITIVE_INFINITY
                val visible = minOf(span, maxOf(width, height, 1).toFloat())
                return ceil(visible / abs(fraction ?: 1f)).toInt().coerceAtLeast(1)
            }
            val material = SceneTextures.material(
                decal.owner, decal.spec.material, extent(box.across, uv?.z()), extent(box.along, uv?.w()), decal.spec,
            ) ?: continue
            if (!material.writesColor && !material.writesRoughness && !material.writesMetallic && material.emission == null) continue
            val color = atlas.image(material.color ?: continue, material.revision, false) ?: continue
            val surface = material.surface?.let { atlas.image(it, material.revision, false) }
            val emission = material.emission?.let { atlas.image(it, material.revision, true) }
            matrix.invertAffine()
            if (!matrix.isFinite) continue
            if (emission != null || (material.unlit && material.writesColor)) hasEmission = true
            for (row in 0..2) for (column in 0..3) data.put(matrix[column, row])
            val inverse = -1f / Vector3f.length(matrix.m02(), matrix.m12(), matrix.m22())
            data.put(matrix.m02() * inverse).put(matrix.m12() * inverse).put(matrix.m22() * inverse).put(decal.angleCos)
            val tint = decal.tint
            linearTint.set(tint.x, tint.y, tint.z, tint.w).toLinear(linearTint)
            data.put(linearTint.r).put(linearTint.g).put(linearTint.b).put(linearTint.a)
            data.put(if (material.writesColor) 1f else 0f)
                .put(if (material.writesRoughness && surface != null) 1f else 0f)
                .put(if (material.writesMetallic && surface != null) 1f else 0f)
                .put(if (material.unlit) 1f else 0f)
            color.write(data)
            write(surface)
            write(emission)
            if (uv == null) data.put(0f).put(0f).put(1f).put(1f)
            else data.put(uv.x()).put(uv.y()).put(uv.z()).put(uv.w())
            size++
        }
        if (size == 0) return
        data.flip()
        grid.build(projection, width, height, this, limit - cellOffset)
    }

    private fun write(region: AtlasRegion?) {
        if (region != null) region.write(data) else repeat(8) { data.put(0f) }
    }

    fun dataWithLights(lights: FloatBuffer): FloatBuffer {
        if (size == 0) return lights
        data.put(0, lights, 0, lights.remaining())
        return data
    }

    fun cellsWithLights(lights: IntBuffer): IntBuffer {
        if (size == 0) return lights
        val total = cellOffset + grid.buffer.remaining()
        if (cells.capacity() < total) cells = BufferUtils.createIntBuffer(total)
        cells.clear()
        cells.put(0, lights, 0, cellOffset)
        cells.put(cellOffset, grid.buffer, 0, grid.buffer.remaining())
        return cells.limit(total)
    }

    private companion object {
        const val STRIDE = 13
    }
}
