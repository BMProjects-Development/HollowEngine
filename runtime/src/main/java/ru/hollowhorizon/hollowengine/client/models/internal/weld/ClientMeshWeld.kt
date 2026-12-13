package ru.hollowhorizon.hollowengine.client.models.internal.weld

import com.mojang.blaze3d.systems.RenderSystem
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.client.models.internal.extrusion.meshExtrusions
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.modelMeshes
import ru.hollowhorizon.hollowengine.client.models.internal.v2.MeshSurface
import ru.hollowhorizon.hollowengine.client.models.internal.v2.meshSurfaces
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.SceneRenderables
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.scene.findEnclosingModelMount
import ru.hollowhorizon.hollowengine.common.models.MeshWeldMode
import ru.hollowhorizon.hollowengine.common.models.MeshWeldSpec
import ru.hollowhorizon.hollowengine.common.scene.Renderable
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.componentsOfType
import java.util.*

/**
 * Client-side [Renderable] implementation of [MeshWeldSpec].
 *
 * Stacks cleanly on top of [MeshExtrusionSpec] when both are present on the same node: consumes
 * the extruded [MeshSurface] if active, otherwise the base [ClientMesh] surface, suppresses that
 * source surface, and submits a GPU-skinned welded [MeshSurface] into [ModelMeshBucket].
 */
internal class ClientMeshWeld : MeshWeldSpec(), Renderable {
    private var layers: List<Layer> = emptyList()

    private val node: SceneObject get() = owner as SceneObject

    override val hasDraws: Boolean get() = isActive && isPrimary()

    override fun onEnable() {
        SceneRenderables.register(node, componentId, this)
        notifyMountAppearance()
    }

    override fun onChanged(paths: Set<SchemaPath>) {
        notifyMountAppearance()
    }

    override fun onDisable() {
        SceneRenderables.unregister(node, componentId)
        releaseAll()
        notifyMountAppearance()
    }

    override fun onDestroy() {
        layers = emptyList()
    }

    override fun collect(owner: SceneObject, id: UUID, frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        if (!isActive || !owner.isActive || !owner.isVisible) return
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
            if (isActive && owner.isVisible && isPrimary()) {
                prepareAll(mount, specs)
            }
        }
        val expectedSlots = owner.meshSurfaces().size
        for (slot in 0 until expectedSlots) {
            bucket.submitLazyStandalone(sceneToView, light) {
                if (isActive && owner.isVisible && isPrimary()) layers.getOrNull(slot)?.mesh else null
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
        val base = node.meshSurfaces()
        if (base.isEmpty()) return emptyList()

        val extrudedByBase = IdentityHashMap<MeshSurface, MeshSurface>()
        for (extrusion in node.meshExtrusions()) {
            for ((source, extruded) in extrusion.prepareAndSurfaces()) {
                if (extruded != null) extrudedByBase[source] = extruded
            }
        }
        return base.map { extrudedByBase[it] ?: it }
    }

    private fun isPrimary(): Boolean = node.meshWelds().firstOrNull() === this

    private fun releaseAll() {
        val current = layers
        if (current.isEmpty()) return
        layers = emptyList()
        if (RenderSystem.isOnRenderThread()) current.forEach(Layer::release)
        else RenderSystem.recordRenderCall { current.forEach(Layer::release) }
    }

    private fun notifyMountAppearance() {
        findEnclosingModelMount(node)?.appearanceChanged()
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
            val key = Key(
                mount.buildVersion,
                specs.map { SpecKey(it.bone, it.mode, it.smoothness, it.segments, it.miterLimit) },
                targets,
            )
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
                val resolved = WeldJointResolver.resolve(node, target, surface.positions, spec) ?: continue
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
                    owner = node,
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

    private data class SpecKey(
        val bone: String,
        val mode: MeshWeldMode,
        val smoothness: Float,
        val segments: Int,
        val miterLimit: Float,
    )

    private data class Key(
        val buildVersion: Int,
        val specs: List<SpecKey>,
        val targets: List<SceneObject?>,
    )
}

internal fun SceneObject.meshWelds(): List<ClientMeshWeld> =
    componentsOfType<ClientMeshWeld>().filter { it.isActive }

private fun SceneObject.activeWeldSpecs(): List<MeshWeldSpec> =
    componentsOfType<MeshWeldSpec>().filter { it.isActive }
