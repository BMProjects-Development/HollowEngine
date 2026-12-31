package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.MeshGeometry
import ru.hollowhorizon.hollowengine.common.models.ProceduralMeshRegistry
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * A procedural mesh on the CPU, one block across: [FLOATS] floats per vertex (position, normal,
 * texture coordinate) and counter-clockwise triangles seen from outside.
 */
class BuiltInMeshData(val vertices: FloatArray, val indices: IntArray) {
    companion object {
        const val FLOATS = 8
    }
}

/** Extensible registry and cache of procedural meshes shared by scene objects and particle batches. */
object BuiltInMeshes {
    private val builders = LinkedHashMap<ResourceLocation, (MeshGeometry) -> BuiltInMeshData>()
    private val built = HashMap<MeshGeometry, BuiltInMeshData>()

    init {
        register(BuiltInMeshIds.PLANE) { plane() }
        register(BuiltInMeshIds.CUBE) { cube() }
        register(BuiltInMeshIds.SPHERE) { sphere(it.segments) }
        register(BuiltInMeshIds.CYLINDER) { cylinder(it.segments, it.caps) }
    }

    @Synchronized
    fun register(id: ResourceLocation, builder: (MeshGeometry) -> BuiltInMeshData) {
        builders[id] = builder
        built.keys.removeIf { it.id == id }
    }

    @Synchronized
    fun unregister(id: ResourceLocation) {
        builders.remove(id)
        built.keys.removeIf { it.id == id }
    }

    @Synchronized
    fun of(geometry: MeshGeometry): BuiltInMeshData = built.getOrPut(geometry) {
        val builder = builders[geometry.id] ?: builders.getValue(BuiltInMeshIds.CUBE)
        builder(geometry)
    }

    /** Axis-aligned local bounds of any registered procedural mesh before node scaling. */
    fun localBounds(id: ResourceLocation, segments: Int = 24, caps: Boolean = true): Bounds3f =
        ProceduralMeshRegistry.localBounds(id, segments, caps)

    class Builder {
        val vertices = ArrayList<Float>()
        val indices = ArrayList<Int>()
        var count = 0

        fun vertex(x: Float, y: Float, z: Float, nx: Float, ny: Float, nz: Float, u: Float, v: Float): Int {
            vertices += x; vertices += y; vertices += z
            vertices += nx; vertices += ny; vertices += nz
            vertices += u; vertices += v
            return count++
        }

        fun triangle(a: Int, b: Int, c: Int) {
            indices += a; indices += b; indices += c
        }

        fun build() = BuiltInMeshData(vertices.toFloatArray(), indices.toIntArray())
    }

    private fun plane(): BuiltInMeshData {
        val builder = Builder()
        builder.vertex(-0.5f, -0.5f, 0f, 0f, 0f, 1f, 0f, 1f)
        builder.vertex(0.5f, -0.5f, 0f, 0f, 0f, 1f, 1f, 1f)
        builder.vertex(0.5f, 0.5f, 0f, 0f, 0f, 1f, 1f, 0f)
        builder.vertex(-0.5f, 0.5f, 0f, 0f, 0f, 1f, 0f, 0f)
        builder.triangle(0, 1, 2)
        builder.triangle(0, 2, 3)
        return builder.build()
    }

    /** Six faces, each with the whole texture; the two edge axes of a face cross into its normal. */
    private fun cube(): BuiltInMeshData {
        val builder = Builder()
        val faces = listOf(
            floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 1f, 0f),
            floatArrayOf(-1f, 0f, 0f, 0f, 0f, 1f, 0f, 1f, 0f),
            floatArrayOf(0f, 1f, 0f, 1f, 0f, 0f, 0f, 0f, -1f),
            floatArrayOf(0f, -1f, 0f, 1f, 0f, 0f, 0f, 0f, 1f),
            floatArrayOf(0f, 0f, 1f, 1f, 0f, 0f, 0f, 1f, 0f),
            floatArrayOf(0f, 0f, -1f, -1f, 0f, 0f, 0f, 1f, 0f),
        )
        faces.forEach { face ->
            val first = builder.count
            for ((a, b) in listOf(-1f to -1f, 1f to -1f, 1f to 1f, -1f to 1f)) {
                builder.vertex(
                    (face[0] + face[3] * a + face[6] * b) * 0.5f,
                    (face[1] + face[4] * a + face[7] * b) * 0.5f,
                    (face[2] + face[5] * a + face[8] * b) * 0.5f,
                    face[0], face[1], face[2],
                    (a + 1f) * 0.5f, 1f - (b + 1f) * 0.5f,
                )
            }
            builder.triangle(first, first + 1, first + 2)
            builder.triangle(first, first + 2, first + 3)
        }
        return builder.build()
    }

    private fun sphere(segments: Int): BuiltInMeshData {
        val builder = Builder()
        val rings = (segments / 2).coerceAtLeast(2)
        for (ring in 0..rings) {
            val phi = PI.toFloat() * ring / rings
            val radius = if (ring == 0 || ring == rings) 0f else sin(phi)
            val ny = cos(phi)
            for (slice in 0..segments) {
                val theta = longitude(slice, segments)
                val nx = radius * cos(theta)
                val nz = radius * sin(theta)
                val u = slice.toFloat() / segments
                builder.vertex(nx * 0.5f, ny * 0.5f, nz * 0.5f, nx, ny, nz, u, ring.toFloat() / rings)
            }
        }
        val row = segments + 1
        for (ring in 0 until rings) {
            for (slice in 0 until segments) {
                val a = ring * row + slice
                val b = a + row
                if (ring > 0) builder.triangle(a, a + 1, b)
                if (ring < rings - 1) builder.triangle(a + 1, b + 1, b)
            }
        }
        return builder.build()
    }

    private fun cylinder(segments: Int, caps: Boolean): BuiltInMeshData {
        val builder = Builder()
        for (row in 0..1) {
            val y = if (row == 0) -0.5f else 0.5f
            val v = if (row == 0) 1f else 0f
            for (slice in 0..segments) {
                val theta = longitude(slice, segments)
                val nx = cos(theta)
                val nz = sin(theta)
                builder.vertex(nx * 0.5f, y, nz * 0.5f, nx, 0f, nz, slice.toFloat() / segments, v)
            }
        }
        val stride = segments + 1
        for (slice in 0 until segments) {
            val bottom = slice
            val top = stride + slice
            builder.triangle(bottom, top, bottom + 1)
            builder.triangle(bottom + 1, top, top + 1)
        }
        if (caps) {
            cap(builder, segments, y = 0.5f, ny = 1f)
            cap(builder, segments, y = -0.5f, ny = -1f)
        }
        return builder.build()
    }

    private fun cap(builder: Builder, segments: Int, y: Float, ny: Float) {
        val center = builder.vertex(0f, y, 0f, 0f, ny, 0f, 0.5f, 0.5f)
        val start = builder.count
        for (slice in 0..segments) {
            val theta = longitude(slice, segments)
            val cx = cos(theta)
            val cz = sin(theta)
            builder.vertex(cx * 0.5f, y, cz * 0.5f, 0f, ny, 0f, 0.5f + cx * 0.5f, 0.5f + cz * 0.5f)
        }
        for (slice in 0 until segments) {
            val a = start + slice
            val b = a + 1
            if (ny > 0f) builder.triangle(center, b, a) else builder.triangle(center, a, b)
        }
    }

    private fun longitude(slice: Int, segments: Int) = if (slice == segments) 0f else TAU * slice / segments

    private const val TAU = (PI * 2.0).toFloat()
}
