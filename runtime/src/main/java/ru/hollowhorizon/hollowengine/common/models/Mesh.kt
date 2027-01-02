package ru.hollowhorizon.hollowengine.common.models

import ru.hollowhorizon.hollowengine.common.textures.TextureConsumer
import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import kotlinx.serialization.Serializable
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.api.schema.SchemaCopyable
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.models.internal.v2.ClientMesh
import ru.hollowhorizon.hollowengine.common.animation.ClipTimed
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.AllowMultiple
import ru.hollowhorizon.hollowengine.common.scene.Bounded
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.Runtime
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.componentRef
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSurface
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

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
sealed interface MeshSource : SchemaCopyable {
    override fun copyForSchema(): MeshSource = this

    /** References a procedural mesh registered in [ProceduralMeshRegistry] by [ResourceLocation]. */
    @Serializable
    @SerialName("procedural")
    data class Procedural(
        @EditorName(Lang.Hollowengine.Gui.SceneMesh.SHAPE) val mesh: String = BuiltInMeshIds.CUBE.toString(),
        @EditorName(Lang.Hollowengine.Gui.SceneMesh.SEGMENTS) val segments: Int = 24,
        @EditorName(Lang.Hollowengine.Gui.SceneMesh.CAPS) val caps: Boolean = true,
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
 * Unified geometry component on a [SceneObject], covering both registered procedural meshes and imported model primitives.
 */
@Registerable
@AllowMultiple
@Syncable
@SerialName("hollowengine:mesh")
@EditorName(Lang.Hollowengine.Gui.SceneMesh.NAME)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Vfx.NODE_CUBE_ID)
@Runtime(ClientMesh::class, LogicalSide.CLIENT)
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.GEOMETRY)
open class Mesh(
    var source: MeshSource = MeshSource.Procedural(),
    @EditorName(Lang.Hollowengine.Gui.SceneMesh.MATERIAL)
    var material: MaterialRef = MaterialRef.Default,
    @EditorName(Lang.Hollowengine.Gui.SceneMesh.LAYERS)
    var layers: List<MaterialRef> = emptyList(),
) : Component(), Bounded, ClipTimed, TextureConsumer {
    override fun textureInputs() = if (layers.isEmpty()) material.textureInputs() else buildList {
        addAll(material.textureInputs())
        for (layer in layers) addAll(layer.textureInputs())
    }

    /** When set, supplies the material's base color texture. */
    var surface: UiSurface? by componentRef()

    constructor(
        meshId: ResourceLocation,
        segments: Int = 24,
        caps: Boolean = true,
        material: MaterialRef = MaterialRef.Default,
        layers: List<MaterialRef> = emptyList(),
    ) : this(MeshSource.Procedural(meshId.toString(), segments, caps), material, layers)

    val proceduralSource: MeshSource.Procedural? get() = source as? MeshSource.Procedural
    val meshId: ResourceLocation get() = proceduralSource?.id ?: BuiltInMeshIds.CUBE
    val segments: Int get() = proceduralSource?.segments ?: 24
    val caps: Boolean get() = proceduralSource?.caps ?: true

    internal val geometry: MeshGeometry?
        get() = proceduralSource?.let { ProceduralMeshRegistry.normalize(it.id, it.segments, it.caps) }

    override fun localBounds(): Bounds3f? =
        proceduralSource?.let { ProceduralMeshRegistry.localBounds(it.id, it.segments, it.caps) }

    companion object {
        const val WHITE_TEXTURE = Assets.Hollowengine.Textures.Particle.WHITE_ID
    }
}

/** Cache key for procedural geometry shared by scene meshes and particle rendering. */
data class MeshGeometry(val id: ResourceLocation, val segments: Int = 0, val caps: Boolean = false) {
    companion object {
        fun of(id: ResourceLocation, segments: Int = 24, caps: Boolean = true): MeshGeometry =
            ProceduralMeshRegistry.normalize(id, segments, caps)
    }
}
