package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import ru.hollowhorizon.hollowengine.client.models.internal.Material
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshGeometry
import ru.hollowhorizon.hollowengine.common.models.MeshShape
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec2f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * A built-in mesh on the CPU, one block across: [FLOATS] floats per vertex (position, normal,
 * texture coordinate) and counter-clockwise triangles seen from outside.
 */
internal class BuiltInMeshData(val vertices: FloatArray, val indices: IntArray) {
    companion object {
        const val FLOATS = 8
    }
}

/** Built-in meshes are shared by scene objects and particle batches. */
internal object BuiltInMeshes {
    private val built = HashMap<MeshGeometry, BuiltInMeshData>()

    @Synchronized
    fun of(geometry: MeshGeometry): BuiltInMeshData = built.getOrPut(geometry) {
        when (geometry.shape) {
            MeshShape.PLANE -> plane()
            MeshShape.CUBE -> cube()
            MeshShape.SPHERE -> sphere(geometry.segments)
            MeshShape.CYLINDER -> cylinder(geometry.segments, geometry.caps)
        }
    }

    /** Builds a model-pipeline [Primitive] from [geometry] without duplicating vertex formulas. */
    fun toPrimitive(geometry: MeshGeometry, material: Material = Material()): Primitive {
        val data = of(geometry)
        val count = data.vertices.size / BuiltInMeshData.FLOATS
        val positions = Array(count) { i ->
            val at = i * BuiltInMeshData.FLOATS
            Vec3f(data.vertices[at], data.vertices[at + 1], data.vertices[at + 2])
        }
        val normals = Array(count) { i ->
            val at = i * BuiltInMeshData.FLOATS + 3
            Vec3f(data.vertices[at], data.vertices[at + 1], data.vertices[at + 2])
        }
        val texCoords = Array(count) { i ->
            val at = i * BuiltInMeshData.FLOATS + 6
            Vec2f(data.vertices[at], data.vertices[at + 1])
        }
        return Primitive(
            positions = positions,
            normals = normals,
            texCoords = texCoords,
            indices = data.indices.copyOf(),
            material = material,
        )
    }

    /** Axis-aligned local bounds of any unit built-in primitive before node scaling. */
    fun localBounds(shape: MeshShape): Bounds3f = Mesh.localBounds(shape)

    private class Builder {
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
            for (slice in 0..segments) {
                val theta = TAU * slice / segments
                val nx = sin(phi) * cos(theta)
                val ny = cos(phi)
                val nz = sin(phi) * sin(theta)
                val u = slice.toFloat() / segments
                builder.vertex(nx * 0.5f, ny * 0.5f, nz * 0.5f, nx, ny, nz, u, ring.toFloat() / rings)
            }
        }
        val row = segments + 1
        for (ring in 0 until rings) {
            for (slice in 0 until segments) {
                val a = ring * row + slice
                val b = a + row
                builder.triangle(a, a + 1, b)
                builder.triangle(a + 1, b + 1, b)
            }
        }
        return builder.build()
    }

    private fun cylinder(segments: Int, caps: Boolean): BuiltInMeshData {
        val builder = Builder()
        for (slice in 0..segments) {
            val theta = TAU * slice / segments
            val nx = cos(theta)
            val nz = sin(theta)
            val u = slice.toFloat() / segments
            builder.vertex(nx * 0.5f, 0.5f, nz * 0.5f, nx, 0f, nz, u, 0f)
            builder.vertex(nx * 0.5f, -0.5f, nz * 0.5f, nx, 0f, nz, u, 1f)
        }
        for (slice in 0 until segments) {
            val top = slice * 2
            val bottom = top + 1
            builder.triangle(top, top + 2, bottom)
            builder.triangle(top + 2, bottom + 2, bottom)
        }
        if (caps) {
            cap(builder, segments, 0.5f)
            cap(builder, segments, -0.5f)
        }
        return builder.build()
    }

    private fun cap(builder: Builder, segments: Int, y: Float) {
        val up = if (y > 0f) 1f else -1f
        val center = builder.vertex(0f, y, 0f, 0f, up, 0f, 0.5f, 0.5f)
        val first = builder.count
        for (slice in 0..segments) {
            val theta = TAU * slice / segments
            builder.vertex(
                cos(theta) * 0.5f, y, sin(theta) * 0.5f,
                0f, up, 0f,
                0.5f + cos(theta) * 0.5f, 0.5f + sin(theta) * 0.5f,
            )
        }
        for (slice in 0 until segments) {
            val current = first + slice
            if (up > 0f) builder.triangle(center, current + 1, current) else builder.triangle(center, current, current + 1)
        }
    }

    private val TAU = (PI * 2.0).toFloat()
}
