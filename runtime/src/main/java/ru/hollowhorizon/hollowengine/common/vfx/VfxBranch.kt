package ru.hollowhorizon.hollowengine.common.vfx

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import net.minecraft.nbt.TagParser
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorHidden
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshShape
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scripting.annotations.Attach
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerDegreesXyz
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import java.util.*

/** Curves are stored on their targets, so copying a branch preserves their binding. */
@Registerable
@Syncable
@Serializable
@Attach(SceneObject::class)
@EditorHidden
@SerialName("hollowengine:vfx/curves")
data class VfxCurves(val tracks: List<VfxNodeCurve> = emptyList())

@Serializable
data class VfxNodeCurve(
    val property: VfxProperty,
    val curves: List<VfxTrackCurve>,
    val binding: @Serializable(ForUuid::class) UUID? = null,
)

internal object VfxBranch {
    private val clockId = bindingId("clock")
    private val settingsId = bindingId("settings")
    private val curvesId = bindingId("curves")
    private val meshId = bindingId("mesh")

    private object AssetContext : SceneContext {
        override val side = LogicalSide.CLIENT
        override fun createLifecycle(owner: ComponentOwner, id: UUID, value: Any): ComponentLifecycle? = null
    }

    fun read(bytes: ByteArray): ScenePrefab {
        if (ScenePrefab.isBinaryNbt(bytes)) return ScenePrefab.read(bytes.inputStream())
        val text = bytes.decodeToString().removePrefix("\uFEFF")
        if (text.isBlank()) return import(VfxEffect.EMPTY)
        val snbt = runCatching { TagParser.parseTag(text) }.getOrNull()
        if (snbt != null && snbt.contains("contents", Tag.TAG_COMPOUND.toInt())) {
            return NBTFormat.deserialize(ScenePrefab.serializer(), snbt)
        }
        return import(VfxFormat.read(text))
    }

    fun import(legacy: VfxEffect): ScenePrefab = Scene(AssetContext).use { scene ->
        val root = scene.create("effect")
        replace(root, legacy)
        ScenePrefab.capture(root)
    }

    fun <T> inspect(prefab: ScenePrefab, action: (SceneObject) -> T): T = Scene(AssetContext).use { scene ->
        val root = scene.create("effect")
        prefab.applyTo(root, syncOnly = false, preserveIds = true)
        action(root)
    }

    fun clock(root: SceneObject): VfxComponent? =
        root.components.values.firstNotNullOfOrNull { (it as? VfxComponent)?.takeIf { value -> value.timeline != null } }

    fun children(root: SceneObject): List<SceneObject> =
        root.children.filterNot { it.isModelMount || clock(it) != null }

    fun drawsMesh(node: SceneObject, binding: UUID): Boolean {
        var parent = node.parent
        while (parent != null) {
            if (clock(parent) != null) return usesMesh(settings(node)) && meshBinding(node) == binding
            if (parent.isModelMount) break
            parent = parent.parent
        }
        return false
    }

    fun alias(node: SceneObject): String = settings(node)?.id ?: node.createdId.toString()

    fun meshBinding(node: SceneObject): UUID? = node.components.entries.firstOrNull { it.value is Mesh }?.key

    private fun settingsBinding(node: SceneObject): UUID? =
        node.components.entries.firstOrNull { it.value is VfxNodeSpec }?.key

    private fun settings(node: SceneObject): VfxNodeSpec? =
        settingsBinding(node)?.let { node.component(it) as? VfxNodeSpec }

    fun settingsEnabled(node: SceneObject): Boolean = settingsBinding(node)?.let(node::componentEnabled) ?: true

    /** The built-in timeline and inspectors still use the original property descriptors. */
    fun project(root: SceneObject, clock: VfxComponent = checkNotNull(clock(root))): VfxEffect {
        val timeline = checkNotNull(clock.timeline)
        val tracks = ArrayList(timeline.tracks)
        fun visit(node: SceneObject): VfxNodeSpec {
            val settings = settingsBinding(node)
            val spec = settings?.let { node.component(it) as? VfxNodeSpec }
            val id = spec?.id ?: node.createdId.toString()
            for (value in node.components.values) {
                if (value !is VfxCurves) continue
                for (track in value.tracks) {
                    if (track.binding == null || track.binding == settings) {
                        tracks.add(VfxTrack(id, track.property, track.curves))
                    }
                }
            }
            val pose = node.localTransform
            val stored = spec?.transform ?: VfxTransform.IDENTITY
            val rotation =
                stored.rotation.takeIf { eulerRotationXyz(it) == pose.rotation } ?: pose.rotation.eulerDegreesXyz()
            val transform = VfxTransform(Vec3f(pose.translation), rotation, Vec3f(pose.scale))
            val mesh = node.components.values.firstNotNullOfOrNull { it as? Mesh }
            val shape = if (mesh != null && usesMesh(spec)) surface(spec, mesh) else spec
            return (shape ?: VfxGroupSpec()).withCommon(
                id, node.name, node.enabled, transform,
                children(node).map(::visit),
            )
        }

        val nodes = children(root).map(::visit)
        return VfxEffect(nodes = nodes, timeline = timeline.copy(tracks = tracks))
    }

    /** Translates an edit from the specialized effect inspector into ordinary scene data. */
    fun replace(root: SceneObject, effect: VfxEffect) {
        val previous = HashMap<String, SceneObject>()
        fun index(owner: SceneObject) {
            for (child in owner.children) {
                if (child.isModelMount || clock(child) != null) continue
                previous.putIfAbsent(alias(child), child)
                index(child)
            }
        }
        index(root)
        val tracks = effect.timeline.tracks.groupBy(VfxTrack::node)
        val ids = HashSet<UUID>()
        fun children(owner: SceneObject?, specs: List<VfxNodeSpec>): ListTag {
            val nested =
                owner?.children.orEmpty().filter { !it.isModelMount && clock(it) != null && it.createdId != null }
            val names = nested.mapTo(HashSet()) { it.name }
            return ListTag().apply {
                for (child in nested) {
                    val id = checkNotNull(child.createdId)
                    ids.add(id)
                    add(SceneTreeData.writeNode(child, false).apply { putUUID("id", id) })
                }
                for (spec in specs) {
                    val old = previous.remove(spec.id)
                    val preferred = spec.name.ifBlank { spec.id.ifBlank { "node" } }
                    var name = preferred
                    var suffix = 2
                    while (!names.add(name)) name = "$preferred (${suffix++})"
                    val preferredId = old?.createdId ?: runCatching { UUID.fromString(spec.id) }.getOrElse {
                        UUID.nameUUIDFromBytes("vfx:${spec.id}".encodeToByteArray())
                    }
                    var id = preferredId
                    var occurrence = 2
                    while (id == root.createdId || !ids.add(id)) {
                        id = UUID.nameUUIDFromBytes("$preferredId/${occurrence++}".encodeToByteArray())
                    }

                    val components = old?.let { SceneComponentData.write(it) } ?: CompoundTag()
                    val primitive = mesh(spec)
                    val binding = old?.let(::meshBinding)
                    if (primitive != null && (old == null || binding != null)) {
                        val value = binding?.let { old?.component(it) as? Mesh }
                        components.putBinding(
                            binding ?: meshId,
                            primitive.copy(color = value?.color ?: primitive.color),
                            binding == null || old?.componentEnabled(binding) == true,
                        )
                    } else if (primitive == null) components.remove(meshId.toString())
                    // Rotation preserves the authored Euler branch for animated and billboard surfaces.
                    val local = spec.withCommon(
                        name = "",
                        enabled = true,
                        transform = VfxTransform(rotation = spec.transform.rotation),
                        children = emptyList()
                    )
                    val settings = old?.let(::settingsBinding)
                    components.putBinding(
                        settings ?: settingsId,
                        local,
                        settings == null || old?.componentEnabled(settings) == true
                    )
                    val previousCurves = old?.component(curvesId) as? VfxCurves
                    val curves = previousCurves?.tracks.orEmpty()
                        .filter { it.binding != null && it.binding != settings } + tracks[spec.id].orEmpty()
                        .map { track ->
                            val binding = if (track.property.isPlacement()) null else settings ?: settingsId
                            VfxNodeCurve(track.property, track.curves, binding)
                        }
                    if (curves.isEmpty()) components.remove(curvesId.toString())
                    else components.putBinding(curvesId, VfxCurves(curves))
                    add(CompoundTag().apply {
                        putUUID("id", id)
                        putString("name", name)
                        putBoolean("enabled", spec.enabled)
                        put(
                            "pose", SceneTreeData.writePose(
                                TrsTransformF().setCompositionOf(
                                    spec.transform.position,
                                    eulerRotationXyz(spec.transform.rotation),
                                    spec.transform.scale,
                                )
                            )
                        )
                        put("components", components)
                        old?.mounts?.let { put("mounts", it.copy()) }
                        old?.unresolvedOverrides?.let { put("overrides", it.copy()) }
                        val children = children(old, spec.children)
                        if (children.isNotEmpty()) put("children", children)
                    })
                }
            }
        }

        val clock = clock(root) ?: VfxComponent()
        val components = SceneComponentData.write(root)
        val existingClockId = root.components.entries.firstOrNull { it.value === clock }?.key
        components.putBinding(
            existingClockId ?: clockId,
            clock.copy(
                effect = "", ownEffect = null,
                timeline = effect.timeline.copy(
                    tracks = effect.timeline.tracks.filter { effect.node(it.node) == null },
                ),
            ),
            existingClockId == null || root.componentEnabled(existingClockId),
        )
        SceneTreeData.apply(root, CompoundTag().apply {
            put("components", components)
            root.mounts?.let { put("mounts", it.copy()) }
            root.unresolvedOverrides?.let { put("overrides", it.copy()) }
            val children = children(root, effect.nodes)
            if (children.isNotEmpty()) put("children", children)
        }, syncOnly = false)
    }

    private fun mesh(spec: VfxNodeSpec): Mesh? = when (spec) {
        is VfxPlaneSpec -> Mesh(MeshShape.PLANE, texture = spec.material.texture)
        is VfxMeshSpec -> spec.geometry.let { Mesh(it.shape, it.segments, it.caps, spec.material.texture) }
        else -> null
    }

    private fun usesMesh(spec: VfxNodeSpec?) = spec is VfxPlaneSpec || spec is VfxMeshSpec

    private fun VfxProperty.isPlacement(): Boolean =
        this == VfxProperty.POSITION || this == VfxProperty.ROTATION || this == VfxProperty.SCALE || this == VfxProperty.ENABLED

    private fun surface(spec: VfxNodeSpec?, mesh: Mesh): VfxNodeSpec {
        if (!usesMesh(spec)) return checkNotNull(spec)
        val source = spec as? VfxSurfaceSpec
        val material = (source?.material ?: VfxMaterialSpec()).copy(texture = mesh.texture)
        val tint = source?.tint ?: VfxColorValue.WHITE
        val appearance = (source as? VfxParticleRendererSpec)?.particle ?: VfxAppearance()
        val align = (source as? VfxMeshSpec)?.alignToVelocity == true
        return when (mesh.shape) {
            MeshShape.PLANE -> ((source as? VfxPlaneSpec)
                ?: VfxPlaneSpec(facing = VfxFacing.NONE)).copy(material = material, tint = tint, particle = appearance)

            MeshShape.CUBE -> VfxCubeSpec(
                material = material,
                tint = tint,
                particle = appearance,
                alignToVelocity = align
            )

            MeshShape.SPHERE -> VfxSphereSpec(
                material = material,
                tint = tint,
                particle = appearance,
                alignToVelocity = align,
                segments = mesh.segments
            )

            MeshShape.CYLINDER -> VfxCylinderSpec(
                material = material,
                tint = tint,
                particle = appearance,
                alignToVelocity = align,
                segments = mesh.segments,
                caps = mesh.caps
            )
        }
    }

    private fun CompoundTag.putBinding(id: UUID, value: Any, enabled: Boolean = true) {
        put(id.toString(), checkNotNull(SceneComponentData.encode(value, enabled)) {
            "Unregistered effect component ${value::class.simpleName}"
        })
    }

    private fun bindingId(name: String): UUID = UUID.nameUUIDFromBytes("hollowengine:vfx/$name".encodeToByteArray())
}
