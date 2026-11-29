package ru.hollowhorizon.hollowengine.client.models.internal.v2

import net.minecraft.resources.ResourceLocation
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.extrusion.meshExtrusionBoundsMargin
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.models.internal.manager.PbrMaterials
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.modelMeshes
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.SceneRenderables
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.scene.findEnclosingModelMount
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.client.vfx.render.SceneMeshDraw
import ru.hollowhorizon.hollowengine.client.vfx.render.meshes
import ru.hollowhorizon.hollowengine.common.models.MaterialBlend
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshSource
import ru.hollowhorizon.hollowengine.common.models.TexturePresets
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.scene.Bounded
import ru.hollowhorizon.hollowengine.common.scene.ComponentLifecycle
import ru.hollowhorizon.hollowengine.common.scene.Renderable
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.BoundsBuilder
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.VfxBlend
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxLighting
import ru.hollowhorizon.hollowengine.common.vfx.VfxMaterialSpec
import java.util.*
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel

/**
 * Unified client-side `@Runtime` for [Mesh] components on [SceneObject]s.
 *
 * Handles both procedural meshes (submitted to [MeshRenderBucket]) and imported/referenced model
 * primitives (submitted to [ModelMeshBucket], preserving [StaticGeometry] instancing and GPU skinning).
 */
internal class ClientMesh(
    val owner: SceneObject,
    val id: UUID,
    private var spec: Mesh,
) : ComponentLifecycle, Renderable, Bounded {
    private var active = false
    private var cachedMount: ClientModelMount? = null
    private var cachedBuildVersion = -1
    private var cachedExternalModel: AssetModel? = null
    private var cachedSurface: MeshSurface? = null

    override val hasDraws: Boolean
        get() {
            if (!active) return false
            return when (spec.source) {
                is MeshSource.Procedural -> spec.geometry != null
                is MeshSource.Asset -> surface() != null
            }
        }

    override fun activate() {
        active = true
        SceneRenderables.register(owner, id, this)
        notifyMountAppearance()
    }

    override fun change(value: Any) {
        val next = value as? Mesh ?: return
        val sourceChanged = spec.source != next.source
        spec = next
        if (sourceChanged) invalidateSurface()
        notifyMountAppearance()
    }

    override fun suspend() {
        active = false
        SceneRenderables.unregister(owner, id)
        notifyMountAppearance()
    }

    override fun remove() {
        active = false
        SceneRenderables.unregister(owner, id)
        notifyMountAppearance()
        invalidateSurface()
    }

    /** Resolves and caches the runtime [MeshSurface] for an asset-backed [Mesh], or null for procedural/missing meshes. */
    fun surface(): MeshSurface? {
        val src = spec.source as? MeshSource.Asset ?: return null

        val mount = findEnclosingModelMount(owner)
        val nodeDefinition = owner.modelSource as? NodeDefinition
        if (mount != null && nodeDefinition != null) {
            val buildVersion = mount.buildVersion
            if (cachedMount === mount && cachedBuildVersion == buildVersion && cachedSurface != null) {
                return cachedSurface
            }
            val primitive = nodeDefinition.mesh?.primitives?.getOrNull(src.primitive) ?: run {
                invalidateSurface()
                return null
            }
            val defaultMaterial = mount.materials.resolve(primitive.material)
            val surface = MeshSurface(
                primitive = primitive,
                owner = owner,
                defaultMaterial = defaultMaterial,
                poseNodes = mount::scenePoseNodes,
                meshId = id,
                resolveMaterial = mount.materials::resolveRef,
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
        val definition = if (src.node.isNotBlank()) {
            assetModel.nodes.firstOrNull { it.name == src.node }
        } else {
            assetModel.nodes.firstOrNull { it.mesh?.primitives?.isNotEmpty() == true }
        } ?: return null
        val primitive = definition.mesh?.primitives?.getOrNull(src.primitive) ?: return null
        val surface = MeshSurface(
            primitive = primitive,
            owner = owner,
            defaultMaterial = primitive.material.copyForInstance(),
            poseNodes = ::emptyMap,
            meshId = id,
            resolveMaterial = ::resolveStandaloneMaterialRef,
        )
        cachedMount = null
        cachedBuildVersion = -1
        cachedExternalModel = assetModel
        cachedSurface = surface
        return surface
    }

    override fun includeBounds(owner: SceneObject, builder: BoundsBuilder) {
        if (!active || !owner.visibleInHierarchy) return
        if (spec.source !is MeshSource.Asset) return
        val local = surface()?.primitive?.localBounds ?: return
        builder.include(local, owner.worldTransform, owner.meshExtrusionBoundsMargin())
    }

    override fun collect(owner: SceneObject, id: UUID, frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        if (!active || !owner.isActive || !owner.visibleInHierarchy) return
        when (spec.source) {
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
        val geometry = spec.geometry ?: return
        val (materialSpec, drawColor) = resolveProceduralMaterial(spec.material)
        val draw = frame.meshes().submit(frame, SceneMeshDraw(materialSpec, geometry, drawColor))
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
        (cachedMount ?: findEnclosingModelMount(owner))?.appearanceChanged()
    }

    private fun resolveProceduralMaterial(ref: MaterialRef): Pair<VfxMaterialSpec, Color> = when (ref) {
        MaterialRef.Default, is MaterialRef.Model -> VfxMaterialSpec(
            texture = Mesh.WHITE_TEXTURE,
            blend = VfxBlend.OPAQUE,
            lighting = VfxLighting.WORLD,
            cull = true,
            depthWrite = true,
        ) to Color.WHITE

        is MaterialRef.Pbr -> {
            val pbr = ref.id.takeIf(String::isNotBlank)?.let(PbrMaterials::get)
            val resolvedTexture = pbr?.texture?.takeIf { it != ModelTexture.MISSING }?.reference ?: Mesh.WHITE_TEXTURE
            val resolvedColor = pbr?.color ?: Color.WHITE
            val blend = when (pbr?.blend) {
                PbrMaterial.Blend.ADDITIVE -> VfxBlend.ADDITIVE
                PbrMaterial.Blend.BLEND -> VfxBlend.BLEND
                PbrMaterial.Blend.OPAQUE, null -> if (resolvedColor.a < 1f) VfxBlend.BLEND else VfxBlend.OPAQUE
            }
            VfxMaterialSpec(
                texture = resolvedTexture,
                blend = blend,
                lighting = if (pbr?.emissive == true) VfxLighting.UNLIT else VfxLighting.WORLD,
                cull = !(pbr?.doubleSided ?: false),
                depthWrite = blend == VfxBlend.OPAQUE,
            ) to resolvedColor
        }

        is MaterialRef.Inline -> {
            val trimmed = ref.texture.trim()
            val resolvedTexture = when {
                TexturePresets.isPreset(trimmed) -> trimmed
                else -> trimmed.takeIf(String::isNotEmpty)?.let(ResourceLocation::tryParse)?.toString()
                    ?: Mesh.WHITE_TEXTURE
            }
            val blend = when (ref.blend) {
                MaterialBlend.ADDITIVE -> VfxBlend.ADDITIVE
                MaterialBlend.BLEND -> VfxBlend.BLEND
                MaterialBlend.OPAQUE -> if (ref.color.a < 1f) VfxBlend.BLEND else VfxBlend.OPAQUE
            }
            VfxMaterialSpec(
                texture = resolvedTexture,
                blend = blend,
                lighting = if (ref.emissive) VfxLighting.UNLIT else VfxLighting.WORLD,
                cull = !ref.doubleSided,
                depthWrite = blend == VfxBlend.OPAQUE,
            ) to ref.color
        }
    }
}

internal fun SceneObject.clientMeshes(): List<ClientMesh> =
    components.keys.mapNotNull { id -> if (componentEnabled(id)) componentLifecycle(id) as? ClientMesh else null }

internal fun SceneObject.meshSurfaces(): List<MeshSurface> =
    components.keys.mapNotNull { id -> (componentLifecycle(id) as? ClientMesh)?.surface() }

internal fun SceneObject.setMeshStretchScale(scale: Vec3f?) {
    for (id in components.keys) {
        val surface = (componentLifecycle(id) as? ClientMesh)?.surface() ?: continue
        if (!surface.primitive.hasSkinning) surface.setStretchScale(scale)
    }
}

internal fun SceneObject.resetMeshMorphWeights() {
    for (id in components.keys) {
        (componentLifecycle(id) as? ClientMesh)?.surface()?.resetMorphWeights()
    }
}
