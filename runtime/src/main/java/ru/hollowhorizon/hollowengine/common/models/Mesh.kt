package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.resources.ResourceLocation
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.manager.PbrMaterials
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.scene.SceneComponentKey
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.client.vfx.render.SceneMeshDraw
import ru.hollowhorizon.hollowengine.client.vfx.render.meshes
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.scene.Bounded
import ru.hollowhorizon.hollowengine.common.scene.Renderable
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scripting.annotations.Attach
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxBlend
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxLighting
import ru.hollowhorizon.hollowengine.common.vfx.VfxMaterialSpec
import java.util.*

/** Standard procedural mesh IDs shipped with HollowEngine. */
object BuiltInMeshIds {
    val PLANE: ResourceLocation = "hollowengine:plane".rl
    val CUBE: ResourceLocation = "hollowengine:cube".rl
    val SPHERE: ResourceLocation = "hollowengine:sphere".rl
    val CYLINDER: ResourceLocation = "hollowengine:cylinder".rl
}

/**
 * Shared metadata registry for procedural meshes, replacing a closed shape enum so addons can register
 * additional procedural geometry types by [ResourceLocation].
 */
object ProceduralMeshRegistry {
    private const val MAX_SEGMENTS = 128
    private val PLANE_BOUNDS = Bounds3f(Vec3f(-0.5f, -0.5f, -0.01f), Vec3f(0.5f, 0.5f, 0.01f))
    private val UNIT_BOUNDS = Bounds3f(Vec3f(-0.5f, -0.5f, -0.5f), Vec3f(0.5f, 0.5f, 0.5f))

    class Entry(
        val id: ResourceLocation,
        val localBounds: (segments: Int, caps: Boolean) -> Bounds3f = { _, _ -> UNIT_BOUNDS },
        val normalize: (segments: Int, caps: Boolean) -> MeshGeometry = { segments, caps ->
            MeshGeometry(id, segments, caps)
        },
    )

    private val entries = LinkedHashMap<ResourceLocation, Entry>()

    init {
        val planeKey = MeshGeometry(BuiltInMeshIds.PLANE, 0, false)
        val cubeKey = MeshGeometry(BuiltInMeshIds.CUBE, 0, false)
        register(Entry(BuiltInMeshIds.PLANE, { _, _ -> PLANE_BOUNDS }, { _, _ -> planeKey }))
        register(Entry(BuiltInMeshIds.CUBE, { _, _ -> UNIT_BOUNDS }, { _, _ -> cubeKey }))
        register(Entry(BuiltInMeshIds.SPHERE, { _, _ -> UNIT_BOUNDS }) { segments, _ ->
            MeshGeometry(BuiltInMeshIds.SPHERE, segments.coerceIn(4, MAX_SEGMENTS), false)
        })
        register(Entry(BuiltInMeshIds.CYLINDER, { _, _ -> UNIT_BOUNDS }) { segments, caps ->
            MeshGeometry(BuiltInMeshIds.CYLINDER, segments.coerceIn(3, MAX_SEGMENTS), caps)
        })
    }

    fun register(entry: Entry) {
        entries[entry.id] = entry
    }

    fun unregister(id: ResourceLocation) {
        entries.remove(id)
    }

    fun get(id: ResourceLocation): Entry? = entries[id]

    fun ids(): List<ResourceLocation> = entries.keys.toList()

    fun normalize(id: ResourceLocation, segments: Int = 24, caps: Boolean = true): MeshGeometry =
        entries[id]?.normalize?.invoke(segments, caps) ?: MeshGeometry(id, segments, caps)

    fun localBounds(id: ResourceLocation, segments: Int = 24, caps: Boolean = true): Bounds3f =
        entries[id]?.localBounds?.invoke(segments, caps) ?: UNIT_BOUNDS
}

/** Where a [Mesh] component obtains its geometry without serializing raw vertex buffers. */
@Serializable
sealed interface MeshSource {
    /** References a procedural mesh registered in [ProceduralMeshRegistry] by [ResourceLocation]. */
    @Serializable
    @SerialName("procedural")
    data class Procedural(
        @EditorName("hollowengine.gui.scene_mesh.shape") val mesh: String = BuiltInMeshIds.CUBE.toString(),
        @EditorName("hollowengine.gui.scene_mesh.segments") val segments: Int = 24,
        @EditorName("hollowengine.gui.scene_mesh.caps") val caps: Boolean = true,
    ) : MeshSource {
        val id: ResourceLocation get() = ResourceLocation.tryParse(mesh) ?: BuiltInMeshIds.CUBE
    }

    /** References a specific primitive imported from a model asset node (vertex buffers stay shared on the asset). */
    @Serializable
    @SerialName("asset")
    data class Asset(
        val model: String = "",
        val node: String = "",
        val primitive: Int = 0,
    ) : MeshSource
}

/**
 * Geometry component on a [SceneObject], covering both registered procedural meshes and imported model primitives.
 */
@Registerable
@Syncable
@Serializable
@SerialName("hollowengine:mesh")
@EditorName("hollowengine.gui.scene_mesh.name")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_cube.svg")
@Attach(SceneObject::class)
data class Mesh(
    val source: MeshSource = MeshSource.Procedural(),
    @EditorName("hollowengine.gui.scene_mesh.material")
    val material: MaterialRef = MaterialRef.Default,
) : Bounded, Renderable {
    constructor(
        meshId: ResourceLocation,
        segments: Int = 24,
        caps: Boolean = true,
        material: MaterialRef = MaterialRef.Default,
    ) : this(MeshSource.Procedural(meshId.toString(), segments, caps), material)

    val proceduralSource: MeshSource.Procedural? get() = source as? MeshSource.Procedural
    val meshId: ResourceLocation get() = proceduralSource?.id ?: BuiltInMeshIds.CUBE
    val segments: Int get() = proceduralSource?.segments ?: 24
    val caps: Boolean get() = proceduralSource?.caps ?: true

    internal val geometry: MeshGeometry?
        get() = proceduralSource?.let { ProceduralMeshRegistry.normalize(it.id, it.segments, it.caps) }

    override val hasDraws: Boolean get() = geometry != null

    override fun localBounds(): Bounds3f? =
        proceduralSource?.let { ProceduralMeshRegistry.localBounds(it.id, it.segments, it.caps) }

    override fun collect(owner: SceneObject, id: UUID, frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        if (!owner.modelVisible || VfxBranch.drawsMesh(owner, id)) return
        val geometry = this.geometry ?: return
        val (spec, drawColor) = resolveProceduralMaterial()
        val draw =
            frame.meshes().submit(frame, SceneComponentKey(owner, id), SceneMeshDraw(spec, geometry, drawColor))
                ?: return
        owner.worldTransform.copyTo(draw.matrix).mulLocal(sceneToView)
        draw.light = light
        frame.viewToPreview?.let { draw.matrix.mulLocal(it) }
    }

    private fun resolveProceduralMaterial(): Pair<VfxMaterialSpec, Color> = when (val ref = material) {
        MaterialRef.Default, is MaterialRef.Model -> VfxMaterialSpec(
            texture = WHITE_TEXTURE,
            blend = VfxBlend.OPAQUE,
            lighting = VfxLighting.WORLD,
            cull = true,
            depthWrite = true,
        ) to Color.WHITE

        is MaterialRef.Pbr -> {
            val pbr = ref.id.takeIf(String::isNotBlank)?.let(PbrMaterials::get)
            val resolvedTexture = pbr?.texture?.takeIf { it != PbrMaterial.MISSING_TEXTURE }?.toString()
                ?: WHITE_TEXTURE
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
            val resolvedTexture = ref.texture.takeIf(String::isNotBlank)?.let(ResourceLocation::tryParse)?.toString()
                ?: WHITE_TEXTURE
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

    companion object {
        const val WHITE_TEXTURE = "hollowengine:textures/particle/white.png"
    }
}

/** Cache key for procedural geometry shared by scene meshes and particle rendering. */
data class MeshGeometry(val id: ResourceLocation, val segments: Int = 0, val caps: Boolean = false) {
    companion object {
        fun of(id: ResourceLocation, segments: Int = 24, caps: Boolean = true): MeshGeometry =
            ProceduralMeshRegistry.normalize(id, segments, caps)
    }
}
