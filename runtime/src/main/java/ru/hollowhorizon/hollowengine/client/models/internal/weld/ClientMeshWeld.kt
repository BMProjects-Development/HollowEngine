package ru.hollowhorizon.hollowengine.client.models.internal.weld

import com.mojang.blaze3d.systems.RenderSystem
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.models.internal.extrusion.meshExtrusions
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.modelMeshes
import ru.hollowhorizon.hollowengine.client.models.internal.v2.MeshSurface
import ru.hollowhorizon.hollowengine.client.models.internal.v2.meshSurfaces
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.SceneRenderables
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.scene.findEnclosingModelMount
import ru.hollowhorizon.hollowengine.common.models.MeshWeldSpec
import ru.hollowhorizon.hollowengine.common.scene.ComponentLifecycle
import ru.hollowhorizon.hollowengine.common.scene.Renderable
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import java.util.*

/**
 * Client-side lifecycle and [Renderable] for [MeshWeldSpec] components on a [SceneObject].
 *
 * Stacks cleanly on top of [MeshExtrusionSpec] when both are present on the same node: consumes
 * the extruded [MeshSurface] if active, otherwise the base [ClientMesh] surface, suppresses that
 * source surface, and submits a GPU-skinned welded [MeshSurface] into [ModelMeshBucket].
 */
internal class ClientMeshWeld(
    val owner: SceneObject,
    val id: UUID,
    private var spec: MeshWeldSpec,
) : ComponentLifecycle, Renderable {
    private var active = false
    private var layers: List<Layer> = emptyList()

    override val hasDraws: Boolean get() = active && isPrimary()

    override fun activate() {
        active = true
        SceneRenderables.register(owner, id, this)
        notifyMountAppearance()
    }

    override fun change(value: Any) {
        val next = value as? MeshWeldSpec ?: return
        spec = next
        notifyMountAppearance()
    }

    override fun suspend() {
        active = false
        SceneRenderables.unregister(owner, id)
        releaseAll()
        notifyMountAppearance()
    }

    override fun remove() {
        active = false
        SceneRenderables.unregister(owner, id)
        releaseAll()
        layers = emptyList()
        notifyMountAppearance()
    }

    override fun collect(owner: SceneObject, id: UUID, frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        if (!active || !owner.isActive || !owner.visibleInHierarchy) return
        if (!isPrimary()) {
            if (layers.isNotEmpty()) releaseAll()
            return
        }

        val mount = findEnclosingModelMount(owner) ?: return
        val specs = owner.activeWeldSpecs()
        if (specs.isEmpty()) {
            if (layers.isNotEmpty()) releaseAll()
            return
        }

        val bucket = frame.modelMeshes()
        bucket.addPreparation {
            if (active && owner.visibleInHierarchy && isPrimary()) {
                prepareAll(mount, specs)
            }
        }
        val expectedSlots = owner.meshSurfaces().size
        for (slot in 0 until expectedSlots) {
            bucket.submitLazyStandalone(sceneToView, light) {
                if (active && owner.visibleInHierarchy && isPrimary()) layers.getOrNull(slot)?.mesh else null
            }
        }
    }

    private fun prepareAll(mount: ClientModelMount, specs: List<MeshWeldSpec>) {
        val inputSurfaces = resolveInputSurfaces()
        if (layers.size != inputSurfaces.size || layers.indices.any { layers[it].source !== inputSurfaces[it] }) {
            releaseAll()
            val poseNodes: () -> Map<Int, SceneObject> = mount::scenePoseNodes
            layers = inputSurfaces.map { Layer(it, poseNodes) }
        }
        for (layer in layers) {
            layer.prepare(mount, specs)
        }
    }

    private fun resolveInputSurfaces(): List<MeshSurface> {
        val base = owner.meshSurfaces()
        if (base.isEmpty()) return emptyList()

        val extrudedByBase = IdentityHashMap<MeshSurface, MeshSurface>()
        for (extrusion in owner.meshExtrusions()) {
            for ((source, extruded) in extrusion.prepareAndSurfaces()) {
                if (extruded != null) extrudedByBase[source] = extruded
            }
        }
        return base.map { extrudedByBase[it] ?: it }
    }

    private fun isPrimary(): Boolean = owner.meshWelds().firstOrNull() === this

    private fun releaseAll() {
        val current = layers
        if (current.isEmpty()) return
        layers = emptyList()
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
        private var preparedKey: Key? = null
        var mesh: MeshSurface? = null
            private set

        fun prepare(mount: ClientModelMount, specs: List<MeshWeldSpec>) {
            val targets = specs.map { spec ->
                spec.bone.takeIf(String::isNotBlank)?.let(mount::findNode)
            }
            val key = Key(mount.buildVersion, specs, targets)
            if (preparedKey == key) return

            val surface = source.primitive.texturedSurface
            if (surface == null || source.primitive.hasSkinning) {
                release()
                preparedKey = key
                return
            }

            var nextJointIndex = 1
            val bindings = ArrayList<WeldBinding>(specs.size)
            for (i in specs.indices) {
                val target = targets[i] ?: continue
                val spec = specs[i]
                val resolved = WeldJointResolver.resolve(owner, target, surface.positions, spec) ?: continue
                val binding = WeldBinding(spec, resolved, nextJointIndex)
                bindings += binding
                nextJointIndex += binding.jointCount
            }

            if (bindings.isEmpty()) {
                release()
                preparedKey = key
                return
            }

            val primitive = WeldMesh.build(source.primitive, bindings, totalJoints = nextJointIndex)
            val evaluator = WeldPoseEvaluator(bindings, totalJoints = nextJointIndex)
            val next = primitive?.takeIf { it.positionsCount > 0 }?.let {
                MeshSurface(
                    primitive = it,
                    owner = owner,
                    defaultMaterial = source.material,
                    poseNodes = poseNodes,
                    meshId = source.meshId,
                    resolveMaterial = { _, _ -> source.material },
                    customSkinMatrices = evaluator::compute,
                ).also {
                    primitive.standaloneRenderer()
                }
            }
            mesh?.primitive?.destroy()
            mesh = next
            preparedKey = key
            replaceSource(next != null)
        }

        fun release() {
            mesh?.primitive?.destroy()
            mesh = null
            preparedKey = null
            replaceSource(false)
        }

        private fun replaceSource(replaced: Boolean) {
            if (source.setSuppressedBy(this@ClientMeshWeld, replaced)) {
                notifyMountAppearance()
            }
        }
    }

    private data class Key(
        val buildVersion: Int,
        val specs: List<MeshWeldSpec>,
        val targets: List<SceneObject?>,
    )
}

internal fun SceneObject.meshWelds(): List<ClientMeshWeld> =
    components.keys.mapNotNull { id -> if (componentEnabled(id)) componentLifecycle(id) as? ClientMeshWeld else null }

private fun SceneObject.activeWeldSpecs(): List<MeshWeldSpec> = components.entries.mapNotNull { (id, component) ->
    if (component is MeshWeldSpec && componentEnabled(id)) component else null
}
