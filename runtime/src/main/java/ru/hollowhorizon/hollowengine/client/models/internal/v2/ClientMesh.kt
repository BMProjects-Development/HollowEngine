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
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.client.vfx.render.SceneMeshDraw
import ru.hollowhorizon.hollowengine.client.vfx.render.meshes
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshSource
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.scene.Renderable
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.componentsOfType
import ru.hollowhorizon.hollowengine.common.utils.math.BoundsBuilder
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxLighting
import ru.hollowhorizon.hollowengine.common.vfx.VfxMaterialSpec
import java.util.*
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel

/**
 * Unified client-side [Renderable] implementation of [Mesh].
 *
 * The world and scene viewport share model programs. VFX meshes keep their own batches.
 */
internal class ClientMesh : Mesh(), Renderable {
    private var localBinding: MeshMaterialBinding? = null
    internal fun materialBinding() = localBinding ?: MeshMaterialBinding().also { localBinding = it }
    private var cachedMount: ClientModelMount? = null
    private var cachedBuildVersion = -1
    private var cachedExternalModel: AssetModel? = null
    private var cachedSurface: MeshSurface? = null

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
        notifyMountAppearance()
    }

    override fun onChanged(paths: Set<SchemaPath>) {
        localBinding = null
        if (paths.any { it.rootField?.name == "source" }) invalidateSurface()
        notifyMountAppearance()
    }

    override fun onDisable() {
        notifyMountAppearance()
    }

    override fun onDestroy() {
        invalidateSurface()
    }

    /** Resolves and caches the runtime [MeshSurface] for an asset-backed [Mesh], or null for procedural/missing meshes. */
    fun surface(): MeshSurface? {
        val src = source as? MeshSource.Asset ?: return null

        val mount = findEnclosingModelMount(node)
        val nodeDefinition = node.modelSource as? NodeDefinition
        if (mount != null && nodeDefinition != null &&
            (src.model.isBlank() || src.model == mount.location?.toString()) &&
            (src.node.isBlank() || src.node == (nodeDefinition.name ?: "Node_${nodeDefinition.index}"))
        ) {
            val buildVersion = mount.buildVersion
            if (cachedMount === mount && cachedBuildVersion == buildVersion && cachedSurface != null) {
                return cachedSurface
            }
            val primitive = nodeDefinition.mesh?.primitives?.getOrNull(src.primitive) ?: run {
                invalidateSurface()
                return null
            }
            val surface = MeshSurface(
                primitive = primitive,
                owner = node,
                defaultMaterial = primitive.material,
                poseNodes = mount::scenePoseNodes,
                meshId = componentId,
            )
            cachedMount = mount
            cachedBuildVersion = buildVersion
            cachedExternalModel = null
            cachedSurface = surface
            return surface
        }

        val location = src.model.takeIf(String::isNotBlank)?.let(ResourceLocation::tryParse) ?: return null
        val assetModel = HollowModelManager.getOrCreate(location).value
        if (cachedMount == null && cachedExternalModel === assetModel && cachedSurface != null) {
            return cachedSurface
        }
        val surface = MeshSurface.external(assetModel, src, node, componentId) ?: return null
        cachedMount = null
        cachedBuildVersion = -1
        cachedExternalModel = assetModel
        cachedSurface = surface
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
        when (source) {
            is MeshSource.Procedural -> collectProcedural(owner, id, frame, sceneToView, light)
            is MeshSource.Asset -> collectAsset(owner, id, frame, sceneToView, light)
        }
    }

    private fun collectProcedural(
        owner: SceneObject,
        id: UUID,
        frame: RenderFrame,
        sceneToView: Matrix4fc,
        light: Int,
    ) {
        if (VfxBranch.drawsMesh(owner, id)) return
        val geom = geometry ?: return
        if (frame.worldGeometry) {
            val primitive = ProceduralWorldMeshes.primitive(geom)
            val surface = cachedSurface?.takeIf { it.primitive === primitive } ?: MeshSurface(
                primitive, owner, primitive.material, ::emptyMap, id,
            ).also { cachedSurface = it }
            surface.image = surfaceTexture()
            frame.modelMeshes().submitStandalone(surface, sceneToView, light)
            return
        }
        val resolved = resolveMaterial()
        val materialSpec = VfxMaterialSpec(
            texture = surfaceTexture()?.toString() ?: resolved.texture.reference ?: Mesh.WHITE_TEXTURE,
            blend = resolved.blend,
            lighting = if (resolved.emissive) VfxLighting.UNLIT else VfxLighting.WORLD,
            cull = !resolved.doubleSided,
            depthTest = resolved.depthTest,
            depthWrite = resolved.depthWrite,
        )
        val draw = frame.meshes().submit(frame, SceneMeshDraw(materialSpec, geom, resolved.color))
        owner.worldTransform.copyTo(draw.matrix).mulLocal(sceneToView)
        draw.light = light
        frame.viewToPreview?.let { draw.matrix.mulLocal(it) }
    }

    private fun collectAsset(
        owner: SceneObject,
        id: UUID,
        frame: RenderFrame,
        sceneToView: Matrix4fc,
        light: Int,
    ) {
        val surface = surface() ?: return
        val image = surfaceTexture()
        if (surface.image != image) {
            surface.image = image
            notifyMountAppearance()
        }

        val mount = cachedMount
        if (mount != null) {
            frame.modelMeshes().submitMounted(mount, surface, sceneToView, light)
        } else {
            frame.modelMeshes().submitStandalone(surface, sceneToView, light)
        }
    }

    private fun invalidateSurface() {
        cachedMount = null
        cachedBuildVersion = -1
        cachedExternalModel = null
        cachedSurface = null
    }

    private fun notifyMountAppearance() {
        (cachedMount ?: findEnclosingModelMount(node))?.appearanceChanged()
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
