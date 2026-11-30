package ru.hollowhorizon.hollowengine.client.models.internal.extrusion

import com.mojang.blaze3d.systems.RenderSystem
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.modelMeshes
import ru.hollowhorizon.hollowengine.client.models.internal.v2.MeshSurface
import ru.hollowhorizon.hollowengine.client.models.internal.v2.meshSurfaces
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.SceneRenderables
import ru.hollowhorizon.hollowengine.client.scene.findEnclosingModelMount
import ru.hollowhorizon.hollowengine.common.models.MeshExtrusionSpec
import ru.hollowhorizon.hollowengine.common.models.MeshWeldSpec
import ru.hollowhorizon.hollowengine.common.scene.ComponentLifecycle
import ru.hollowhorizon.hollowengine.common.scene.Renderable
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import java.util.*
import kotlin.math.abs

/**
 * Client-side lifecycle and [Renderable] for a [MeshExtrusionSpec] component on a [SceneObject].
 *
 * Suppresses the owning node's extrudable [MeshSurface]s once built and submits the extruded geometry
 * directly into [ModelMeshBucket] inside [RenderFrame].
 */
internal class ClientMeshExtrusion(
    val owner: SceneObject,
    val id: UUID,
    private var spec: MeshExtrusionSpec,
) : ComponentLifecycle, Renderable {
    private var layers: List<Layer> = emptyList()
    private var active = false

    val boundsMargin: Float
        get() = if (active) abs(spec.thickness) * ExtrusionMesh.MITER_LIMIT else 0f

    override val hasDraws: Boolean get() = active

    override fun activate() {
        active = true
        SceneRenderables.register(owner, id, this)
        notifyMountAppearance()
    }

    override fun change(value: Any) {
        val next = value as? MeshExtrusionSpec ?: return
        spec = next
        notifyMountAppearance()
    }

    override fun suspend() {
        active = false
        SceneRenderables.unregister(owner, id)
        releaseAll()
    }

    override fun remove() {
        active = false
        SceneRenderables.unregister(owner, id)
        releaseAll()
        layers = emptyList()
    }

    override fun collect(owner: SceneObject, id: UUID, frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        if (!active || !owner.isActive || !owner.visibleInHierarchy) return

        syncLayers()
        val current = layers
        if (current.isEmpty()) return

        val bucket = frame.modelMeshes()
        bucket.addPreparation {
            if (active && owner.visibleInHierarchy) current.forEach(Layer::prepare)
        }
        for (layer in current) {
            bucket.submitLazyStandalone(sceneToView, light) {
                if (active && owner.visibleInHierarchy) layer.mesh else null
            }
        }
    }

    /** Ensures extruded meshes are up to date and returns the active extruded surfaces for downstream modifiers. */
    internal fun prepareAndSurfaces(): List<Pair<MeshSurface, MeshSurface?>> {
        if (!active || !owner.isActive || !owner.visibleInHierarchy) return emptyList()
        syncLayers()
        layers.forEach(Layer::prepare)
        return layers.map { it.source to it.mesh }
    }

    private fun syncLayers() {
        val extrudable = owner.meshSurfaces().filter { it.primitive.supportsExtrusion }
        if (layers.size == extrudable.size && layers.indices.all { layers[it].source === extrudable[it] }) return
        releaseAll()
        val mount = findEnclosingModelMount(owner)
        val poseNodes: () -> Map<Int, SceneObject> = mount?.let { it::scenePoseNodes } ?: ::emptyMap
        layers = extrudable.map { Layer(it, poseNodes) }
    }

    private fun releaseAll() {
        val current = layers
        if (current.isEmpty()) return
        if (RenderSystem.isOnRenderThread()) current.forEach(Layer::release)
        else RenderSystem.recordRenderCall { current.forEach(Layer::release) }
    }

    private fun notifyMountAppearance() {
        findEnclosingModelMount(owner)?.appearanceChanged()
    }

    private inner class Layer(
        val source: MeshSurface,
        private val poseNodes: () -> Map<Int, SceneObject>,
    ) {
        private var prepared: Key? = null
        var mesh: MeshSurface? = null
            private set

        fun prepare() {
            val texture = if (spec.thickness != 0f) MaterialTexelMasks.texture(source.material) else null
            val retainSurface = owner.hasActiveMeshWeld()
            val key = Key(texture, MaterialTexelMasks.revision, spec.thickness, retainSurface)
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
            val primitive = ExtrusionMesh.build(source.primitive, mask, key.thickness, retainSurface = retainSurface)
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

        fun release() {
            mesh?.primitive?.destroy()
            mesh = null
            prepared = null
            replaceSource(false)
        }

        private fun replaceSource(replaced: Boolean) {
            if (source.setSuppressedBy(this@ClientMeshExtrusion, replaced)) {
                notifyMountAppearance()
            }
        }
    }

    private data class Key(
        val texture: MaterialTexelMasks.Texture?,
        val revision: Int,
        val thickness: Float,
        val retainSurface: Boolean,
    )
}

private fun SceneObject.hasActiveMeshWeld(): Boolean =
    components.any { (id, component) -> component is MeshWeldSpec && componentEnabled(id) }

internal fun SceneObject.meshExtrusions(): List<ClientMeshExtrusion> =
    components.keys.mapNotNull { id -> if (componentEnabled(id)) componentLifecycle(id) as? ClientMeshExtrusion else null }

internal fun SceneObject.meshExtrusionBoundsMargin(): Float =
    meshExtrusions().maxOfOrNull(ClientMeshExtrusion::boundsMargin) ?: 0f
