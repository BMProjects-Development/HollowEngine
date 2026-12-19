package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshGeometry
import ru.hollowhorizon.hollowengine.common.utils.math.Vec2f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

/** Scene meshes use model programs for world and shadow passes. Particle meshes keep their own pipeline. */
internal object ProceduralWorldMeshes {
    private class Entry(val data: BuiltInMeshData, val primitive: Primitive)
    private val cache = mutableMapOf<MeshGeometry, Entry>()

    fun primitive(geometry: MeshGeometry): Primitive {
        val data = BuiltInMeshes.of(geometry)
        val previous = cache[geometry]
        if (previous?.data === data) return previous.primitive
        val primitive = data.toPrimitive()
        cache[geometry] = Entry(data, primitive)
        previous?.primitive?.destroy()
        return primitive
    }

    fun clear() {
        cache.values.forEach { it.primitive.destroy() }
        cache.clear()
    }

    private fun BuiltInMeshData.toPrimitive(): Primitive {
        val stride = BuiltInMeshData.FLOATS
        val count = vertices.size / stride
        fun vector(at: Int) = Vec3f(vertices[at], vertices[at + 1], vertices[at + 2])
        return Primitive(
            positions = Array(count) { vector(it * stride) },
            normals = Array(count) { vector(it * stride + 3) },
            texCoords = Array(count) { Vec2f(vertices[it * stride + 6], vertices[it * stride + 7]) },
            indices = indices,
            material = PbrMaterial(texture = checkNotNull(ModelTexture.parse(Mesh.WHITE_TEXTURE))),
            retainSurface = false,
        )
    }
}
