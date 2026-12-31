package ru.hollowhorizon.hollowengine.client.models.internal.v2

import net.minecraft.resources.ResourceLocation
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.extrusion.meshExtrusionBoundsMargin
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.ProceduralWorldMeshes
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.modelMeshes
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.scene.findEnclosingModelMount
import ru.hollowhorizon.hollowengine.client.ui.panels.surfaceTexture
import ru.hollowhorizon.hollowengine.client.vfx.ParticleBranch
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshSource
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.scene.Renderable
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.componentsOfType
import ru.hollowhorizon.hollowengine.common.utils.math.BoundsBuilder
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.*
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel

/**
 * Unified client-side [Renderable] implementation of [Mesh].
 *
 * The world, emitter templates and scene viewport share model geometry and materials.
 */
internal class ClientMesh : Mesh(), Renderable {
    private var localBinding: MeshMaterialBinding? = null
    private var layerBindings: Array<MeshMaterialBinding>? = null

    internal fun materialBinding(pass: Int): MeshMaterialBinding {
        if (pass == 0) return localBinding ?: MeshMaterialBinding().also { localBinding = it }
        val bindings = layerBindings?.takeIf { it.size == layers.size }
            ?: Array(layers.size) { MeshMaterialBinding() }.also { layerBindings = it }
        return bindings[pass - 1]
    }

    /** Inactive templates can change source without receiving onChanged. */
    private class Binding(
        val source: MeshSource,
        val surface: MeshSurface,
        val mount: ClientModelMount? = null,
        val external: AssetModel? = null,
    ) {
        val version = mount?.buildVersion
    }

    private var binding: Binding? = null

    private val node: SceneObject get() = owner as SceneObject

    override val hasDraws: Boolean
        get() {
            if (!isActive) return false
            return when (source) {
                is MeshSource.Procedural -> geometry != null
                is MeshSource.Asset -> surface() != null
            }
        }

    override fun onEnable() {
        localBinding = null
        layerBindings = null
        notifyMountAppearance()
    }

    override fun onChanged(paths: Set<SchemaPath>) {
        localBinding = null
        layerBindings = null
        if (paths.any { it.rootField?.name == "source" }) binding = null
        notifyMountAppearance()
    }

    override fun onDisable() {
        notifyMountAppearance()
    }

    override fun onDestroy() {
        binding = null
    }

    /** Resolves and caches the runtime [MeshSurface] for an asset-backed [Mesh], or null for procedural/missing meshes. */
    fun surface(): MeshSurface? {
        val src = source as? MeshSource.Asset ?: return null
        val cached = binding?.takeIf { it.source == src }

        val mount = findEnclosingModelMount(node)
        val nodeDefinition = node.modelSource as? NodeDefinition
        if (mount != null && nodeDefinition != null &&
            (src.model.isBlank() || src.model == mount.location?.toString()) &&
            (src.node.isBlank() || src.node == (nodeDefinition.name ?: "Node_${nodeDefinition.index}"))
        ) {
            if (cached != null && cached.mount === mount && cached.version == mount.buildVersion) {
                return cached.surface
            }
            val primitive = nodeDefinition.mesh?.primitives?.getOrNull(src.primitive) ?: run {
                binding = null
                return null
            }
            val surface = MeshSurface(
                primitive = primitive,
                owner = node,
                defaultMaterial = primitive.material,
                poseNodes = mount::scenePoseNodes,
                meshId = componentId,
                sharedSlot = if (primitive.isDynamic) null else MeshSurface.AssetSlot(mount.model, nodeDefinition.index),
            )
            binding = Binding(src, surface, mount = mount)
            return surface
        }

        val location = src.model.takeIf(String::isNotBlank)?.let(ResourceLocation::tryParse) ?: return null
        val assetModel = HollowModelManager.getOrCreate(location).value
        if (cached != null && cached.external === assetModel) return cached.surface
        val surface = MeshSurface.external(assetModel, src, node, componentId) ?: return null
        binding = Binding(src, surface, external = assetModel)
        return surface
    }

    override fun includeBounds(owner: SceneObject, builder: BoundsBuilder) {
        if (!isActive || !owner.isVisible) return
        if (source is MeshSource.Procedural) {
            super.includeBounds(owner, builder)
            return
        }
        val local = surface()?.primitive?.localBounds ?: return
        builder.include(local, owner.worldTransform, owner.meshExtrusionBoundsMargin())
    }

    override fun collect(owner: SceneObject, id: UUID, frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        if (!isActive || !owner.isActive || !owner.isVisible) return
        val instance = ParticleBranch.standalone(owner, id, this)
        if (instance != null) {
            instance.submit(frame, sceneToView, light)
            return
        }
        val surface = renderSurface() ?: return
        val mount = binding?.mount
        if (mount != null) {
            frame.modelMeshes().submitMounted(mount, surface, sceneToView, light)
        } else {
            frame.modelMeshes().submitStandalone(surface, sceneToView, light)
        }
    }

    internal fun renderSurface(): MeshSurface? {
        val src = source
        val surface = if (src is MeshSource.Procedural) {
            val primitive = ProceduralWorldMeshes.primitive(geometry ?: return null)
            binding?.takeIf { it.source == src && it.surface.primitive === primitive }?.surface ?: MeshSurface(
                primitive, node, primitive.material, ::emptyMap, componentId,
            ).also { binding = Binding(src, it) }
        } else surface() ?: return null
        val image = surfaceTexture()
        if (surface.image != image) {
            surface.image = image
            notifyMountAppearance()
        }
        return surface
    }

    private fun notifyMountAppearance() {
        (binding?.mount ?: findEnclosingModelMount(node))?.appearanceChanged()
    }
}

internal fun SceneObject.meshSurfaces(): List<MeshSurface> =
    componentsOfType<ClientMesh>().mapNotNull(ClientMesh::surface)

internal fun SceneObject.setMeshStretchScale(scale: Vec3f?) {
    for (mesh in componentsOfType<ClientMesh>()) {
        val surface = mesh.surface() ?: continue
        if (!surface.primitive.hasSkinning) surface.setStretchScale(scale)
    }
}

internal fun SceneObject.resetMeshMorphWeights() {
    for (mesh in componentsOfType<ClientMesh>()) {
        mesh.surface()?.resetMorphWeights()
    }
}
