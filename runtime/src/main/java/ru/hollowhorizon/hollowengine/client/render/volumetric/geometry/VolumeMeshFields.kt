package ru.hollowhorizon.hollowengine.client.render.volumetric.geometry

import org.joml.Matrix4fc
import org.joml.Vector4fc
import org.lwjgl.opengl.GL33.*
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.MeshPose
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.StaticPart
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.StaticSlot
import ru.hollowhorizon.hollowengine.client.render.FrameStorage
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials

/** Render-thread cache. A field is borrowed until the next prepare call. */
internal object VolumeMeshFields {
    private const val BYTE_BUDGET = 64L * 1024 * 1024
    private const val MAX_SLICES = 4 * Int.SIZE_BITS - 1
    private data class Key(val primitive: Primitive, val grid: FieldGrid, val shell: Float, val interior: Boolean)
    private val cache = LinkedHashMap<Key, Cached>(16, 0.75f, true)
    private val dynamicStorage = FrameStorage.Entry(::discardDynamic)
    private val scratchStorage = FrameStorage.Entry(::releaseScratch)
    private var bytes = 0L
    private var dynamic: VolumeMeshField? = null
    private var lastKey: Key? = null
    private var lastPose: MeshPose? = null
    private var voxelizer: MeshVoxelizer? = null
    private val programs = mutableMapOf<String?, MeshCapture?>()
    private var maxVertices = 0

    private class Cached(key: Key, val field: VolumeMeshField) {
        private val storage = FrameStorage.Entry {
            cache.remove(key)
            release()
        }

        fun borrow(): VolumeMeshField {
            storage.touch()
            return field
        }

        fun close() {
            storage.forget()
            release()
        }

        private fun release() {
            bytes -= field.bytes
            field.close()
        }
    }

    /** [shell] is the maximum local-space reach of the material outside the mesh. */
    fun prepare(
        primitive: Primitive,
        pose: MeshPose?,
        part: StaticPart?,
        slot: StaticSlot?,
        shell: Float,
        interior: Boolean,
        resolution: Int,
        material: PbrMaterial? = null,
        modelView: Matrix4fc? = null,
        uvWindow: Vector4fc? = null,
    ): VolumeMeshField? {
        val count = slot?.indexCount ?: primitive.indices?.size ?: (primitive.positionsCount / 3)
        if (count < 3 || !shell.isFinite() || shell < 0f || resolution < 2) return null
        val path = (material ?: primitive.material).surface.graph
        if (interior && !primitive.isClosed) {
            ShaderMaterials.warn(path, "Interior requires a closed mesh. Use Shell for open surfaces.")
            return null
        }
        if (maxVertices == 0) maxVertices = glGetInteger(GL_MAX_TEXTURE_BUFFER_SIZE) / 2
        if (count > maxVertices) {
            ShaderMaterials.warn(path, "Volume mesh needs $count vertices, exceeding the GPU buffer limit of $maxVertices.")
            return null
        }
        val offset = if (material?.hasVertexOffset == true) {
            val graph = ShaderMaterials.read(path)
            if (modelView == null || graph == null) {
                ShaderMaterials.warn(path, "Volume mesh vertex offset is unavailable.")
                return null
            }
            graph
        } else null
        val animated = offset != null || pose != null
        val limit = resolution.coerceAtMost(MAX_SLICES)
        val span = primitive.localBounds?.span ?: 0f
        val padding = fieldPadding(span, shell, limit)
        val bounds = if (animated) null else primitive.localBounds
        val grid = FieldGrid.fit(bounds, padding, limit)
        val key = Key(primitive, grid, padding, interior)
        if (!animated) cache[key]?.let { return it.borrow() }
        if (offset == null && pose != null && pose === lastPose && key == lastKey) return dynamic

        val programKey = if (offset == null) null else path
        if (programKey !in programs) {
            programs[programKey] = try {
                MeshCapture.create(offset)
            } catch (failure: Exception) {
                ShaderMaterials.warn(path, failure.message ?: "Cannot capture the volume mesh")
                null
            }
        }
        val capture = programs[programKey] ?: return null
        return meshFieldPass {
            val existing = if (animated) {
                lastKey = null
                lastPose = null
                val current = dynamic
                dynamic = null
                if (current?.grid == grid) current else {
                    current?.close()
                    null
                }
            } else null
            val field = existing ?: VolumeMeshField(grid)
            try {
                field.reserve(count)
                capture.draw(field, primitive, pose, part, slot, material, modelView, uvWindow)
                glActiveTexture(GL_TEXTURE0)
                val rasterizer = voxelizer ?: MeshVoxelizer().also { voxelizer = it }
                scratchStorage.touch()
                rasterizer.rasterize(field, padding, interior, span)
            } catch (failure: Throwable) {
                field.close()
                throw failure
            }
            if (animated || field.bytes > BYTE_BUDGET) {
                if (!animated) dynamic?.close()
                dynamic = field
                dynamicStorage.touch()
                lastPose = pose
                lastKey = key.takeIf { offset == null }
            } else {
                if ((dynamic?.bytes ?: 0L) + field.bytes > BYTE_BUDGET) discardDynamic()
                cache[key] = Cached(key, field).also { it.borrow() }
                bytes += field.bytes
            }
            evict()
            field
        }
    }

    private fun evict() {
        val entries = cache.entries.iterator()
        while (bytes + (dynamic?.bytes ?: 0L) > BYTE_BUDGET && entries.hasNext()) {
            val old = entries.next().value
            entries.remove()
            old.close()
        }
    }

    private fun discardDynamic() {
        dynamic?.close()
        dynamic = null
        lastKey = null
        lastPose = null
    }

    private fun releaseScratch() {
        voxelizer?.close()
        voxelizer = null
    }

    fun endFrame() {
        if ((dynamic?.bytes ?: 0L) > BYTE_BUDGET) discardDynamic()
        lastKey = null
        lastPose = null
    }

    fun invalidate(paths: Set<String>) {
        for (path in paths) programs.remove(path)?.close()
    }

    fun clear() {
        dynamicStorage.forget()
        scratchStorage.forget()
        discardDynamic()
        releaseScratch()
        cache.values.forEach(Cached::close)
        cache.clear()
        bytes = 0
        programs.values.forEach { it?.close() }
        programs.clear()
        maxVertices = 0
    }
}
