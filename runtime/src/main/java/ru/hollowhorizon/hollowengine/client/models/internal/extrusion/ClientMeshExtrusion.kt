package ru.hollowhorizon.hollowengine.client.models.internal.extrusion

import com.mojang.blaze3d.systems.RenderSystem
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.RenderContext
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.RenderPipeline
import ru.hollowhorizon.hollowengine.client.models.internal.v2.MeshSurface
import ru.hollowhorizon.hollowengine.common.models.MeshExtrusionSpec
import ru.hollowhorizon.hollowengine.common.scene.ComponentLifecycle
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import kotlin.math.abs

/**
 * Client-side lifecycle for a [MeshExtrusionSpec] component on a [SceneObject], extruding the owning node's
 * [MeshSurface]s and applying spec updates through [change].
 */
internal class ClientMeshExtrusion(
    val owner: SceneObject,
    private var spec: MeshExtrusionSpec,
) : ComponentLifecycle {
    private var layers: List<Layer> = emptyList()
    private var onAppearanceChanged: (() -> Unit)? = null
    private var active = false

    val boundsMargin: Float
        get() = if (active) abs(spec.thickness) * ExtrusionMesh.MITER_LIMIT else 0f

    override fun activate() {
        active = true
    }

    override fun change(value: Any) {
        val next = value as? MeshExtrusionSpec ?: return
        spec = next
    }

    override fun suspend() {
        active = false
        releaseAll()
    }

    override fun remove() {
        active = false
        releaseAll()
        layers = emptyList()
        onAppearanceChanged = null
    }

    fun bind(meshes: List<MeshSurface>, poseNodes: () -> Map<Int, SceneObject>, onAppearanceChanged: () -> Unit) {
        val extrudable = meshes.filter { it.primitive.supportsExtrusion }
        val same = layers.size == extrudable.size && layers.indices.all { layers[it].source === extrudable[it] }
        this.onAppearanceChanged = onAppearanceChanged
        if (same) return
        releaseAll()
        layers = extrudable.map { Layer(it, poseNodes) }
    }

    fun collectCommands(pipeline: RenderPipeline) {
        if (layers.isEmpty()) return
        pipeline.requireImmediateMeshes()
        pipeline.addPreparation {
            if (active && owner.modelVisible) layers.forEach(Layer::prepare)
        }
        if (layers.any { it.source.primitive.isDynamic }) {
            pipeline.addSkinnable {
                if (active && owner.modelVisible) layers.forEach(Layer::deform)
            }
        }
        pipeline.addVAORenderable {
            if (active && owner.modelVisible) layers.forEach { it.draw(this) }
        }
    }

    private fun releaseAll() {
        val current = layers
        if (current.isEmpty()) return
        if (RenderSystem.isOnRenderThread()) current.forEach(Layer::release)
        else RenderSystem.recordRenderCall { current.forEach(Layer::release) }
    }

    private inner class Layer(
        val source: MeshSurface,
        private val poseNodes: () -> Map<Int, SceneObject>,
    ) {
        private var prepared: Key? = null
        private var mesh: MeshSurface? = null

        fun prepare() {
            val texture = if (spec.thickness != 0f) MaterialTexelMasks.texture(source.material) else null
            val key = Key(texture, MaterialTexelMasks.revision, spec.thickness)
            if (prepared == key) return
            if (texture == null) {
                release()
                prepared = key
                return
            }

            val mask = MaterialTexelMasks.get(texture)
            if (mask == null) {
                release()
                if (MaterialTexelMasks.isReady(texture)) prepared = key
                return
            }
            val primitive = ExtrusionMesh.build(source.primitive, mask, key.thickness)
            val next = primitive?.takeIf { it.positionsCount > 0 }?.let {
                MeshSurface(it, owner, source.material, poseNodes).also {
                    primitive.standaloneRenderer()
                }
            }
            mesh?.primitive?.destroy()
            mesh = next
            prepared = key
            replaceSource(primitive != null)
        }

        fun deform() {
            val mesh = mesh ?: return
            mesh.primitive.standaloneRenderer().deform(mesh)
        }

        fun draw(context: RenderContext) {
            val mesh = mesh ?: return
            mesh.primitive.standaloneRenderer().draw(context, mesh)
        }

        fun release() {
            mesh?.primitive?.destroy()
            mesh = null
            prepared = null
            replaceSource(false)
        }

        private fun replaceSource(replaced: Boolean) {
            if (source.replaced == replaced) return
            source.replaced = replaced
            onAppearanceChanged?.invoke()
        }
    }

    private data class Key(val texture: MaterialTexelMasks.Texture?, val revision: Int, val thickness: Float)
}

internal fun SceneObject.meshExtrusions(): List<ClientMeshExtrusion> =
    components.keys.mapNotNull { id -> if (componentEnabled(id)) componentLifecycle(id) as? ClientMeshExtrusion else null }

internal fun SceneObject.meshExtrusionMargin(): Float =
    components.entries.firstNotNullOfOrNull { (id, value) ->
        if (!componentEnabled(id)) return@firstNotNullOfOrNull null
        (componentLifecycle(id) as? ClientMeshExtrusion)?.boundsMargin
            ?: (value as? MeshExtrusionSpec)?.let { abs(it.thickness) * ExtrusionMesh.MITER_LIMIT }
    } ?: 0f
