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
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.migration.LegacyVfxMigration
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
    internal val clockId = bindingId("clock")
    internal val settingsId = bindingId("settings")
    internal val curvesId = bindingId("curves")
    internal val meshId = bindingId("mesh")

    fun read(bytes: ByteArray): ScenePrefab {
        if (!ScenePrefab.isBinaryNbt(bytes)) {
            val text = bytes.decodeToString().removePrefix("\uFEFF")
            val snbt = if (text.isBlank()) null else runCatching { TagParser.parseTag(text) }.getOrNull()
            if (snbt != null && (snbt.contains("ops") || snbt.contains("contents") || snbt.contains("base"))) {
                return ScenePrefab.readTag(snbt)
            }
            return LegacyVfxMigration.readLegacyPrefab(bytes, text)
        }
        return LegacyVfxMigration.readLegacyPrefab(bytes)
    }

    fun import(legacy: VfxEffect): ScenePrefab = LegacyVfxMigration.importEffect(legacy)

    fun <T> inspect(prefab: ScenePrefab, action: (SceneObject) -> T): T = Scene(SceneContext.CLIENT_DATA).use { scene ->
        val root = scene.create("effect")
        prefab.applyTo(root, syncOnly = false, preserveIds = true)
        action(root)
    }

    internal fun clockBinding(root: SceneObject): Pair<UUID, VfxComponent>? =
        root.components.entries.firstNotNullOfOrNull { (id, value) ->
            (value as? VfxComponent)?.takeIf { it.timeline != null }?.let { id to it }
        }

    fun clock(root: SceneObject): VfxComponent? = clockBinding(root)?.second

    fun children(root: SceneObject): List<SceneObject> =
        root.children.filterNot { clock(it) != null }

    fun drawsMesh(node: SceneObject, binding: UUID): Boolean {
        var parent = node.parent
        while (parent != null) {
            if (clock(parent) != null) return usesMesh(settings(node)) && meshBinding(node) == binding
            parent = parent.parent
        }
        return false
    }

    fun alias(node: SceneObject): String = settings(node)?.id ?: node.createdId?.toString() ?: node.address.toString()

    fun meshBinding(node: SceneObject): UUID? = node.components.entries.firstOrNull { it.value is Mesh }?.key

    internal fun settingsBinding(node: SceneObject): UUID? =
        node.components.entries.firstOrNull { it.value is VfxNodeSpec }?.key

    internal fun settings(node: SceneObject): VfxNodeSpec? =
        settingsBinding(node)?.let { node.component(it) as? VfxNodeSpec }

    fun settingsEnabled(node: SceneObject): Boolean = settingsBinding(node)?.let(node::componentEnabled) ?: true

    internal fun nodeTransform(node: SceneObject, spec: VfxNodeSpec? = settings(node)): VfxTransform {
        val pose = node.localTransform
        val stored = spec?.transform ?: VfxTransform.IDENTITY
        val rotation =
            stored.rotation.takeIf { eulerRotationXyz(it) == pose.rotation } ?: pose.rotation.eulerDegreesXyz()
        return VfxTransform(Vec3f(pose.translation), rotation, Vec3f(pose.scale))
    }

    internal fun nodeSpec(node: SceneObject): VfxNodeSpec {
        val spec = settings(node)
        val mesh = node.components.values.firstNotNullOfOrNull { it as? Mesh }
        val shape = if (mesh != null && usesMesh(spec)) surface(spec, mesh) else spec
        return (shape ?: VfxGroupSpec()).withCommon(
            alias(node), node.name, node.enabled, nodeTransform(node, spec), emptyList(),
        )
    }

    internal fun curves(node: SceneObject, settingsBinding: UUID? = settingsBinding(node)): List<VfxNodeCurve> =
        buildList {
            for (value in node.components.values) {
                if (value !is VfxCurves) continue
                for (track in value.tracks) {
                    if (track.binding == null || track.binding == settingsBinding) add(track)
                }
            }
        }

    internal fun expressions(root: SceneObject): List<String> = buildList {
        fun visit(node: SceneObject) {
            addAll(nodeSpec(node).expressions())
            children(node).forEach(::visit)
        }
        children(root).forEach(::visit)
        clock(root)?.timeline?.sections?.forEach { addAll(it.conditions()) }
    }.filter { it.isNotBlank() }.distinct()

    /** The built-in timeline and inspectors still use the original property descriptors. */
    fun project(root: SceneObject, clock: VfxComponent = checkNotNull(clock(root))): VfxEffect {
        val timeline = checkNotNull(clock.timeline)
        val tracks = ArrayList(timeline.tracks)
        fun visit(node: SceneObject): VfxNodeSpec {
            val base = nodeSpec(node)
            curves(node).forEach { track ->
                tracks.add(VfxTrack(base.id, track.property, track.curves))
            }
            return base.withCommon(children = children(node).map(::visit))
        }

        val nodes = children(root).map(::visit)
        return VfxEffect(nodes = nodes, timeline = timeline.copy(tracks = tracks))
    }

    /** Translates an edit from the specialized effect inspector into ordinary scene data. */
    fun replace(root: SceneObject, effect: VfxEffect) {
        val previous = HashMap<String, SceneObject>()
        fun index(owner: SceneObject) {
            for (child in owner.children) {
                if (clock(child) != null) continue
                previous.putIfAbsent(alias(child), child)
                index(child)
            }
        }
        index(root)
        val tracks = effect.timeline.tracks.groupBy(VfxTrack::node)
        val ids = HashSet<UUID>()
        fun children(owner: SceneObject?, specs: List<VfxNodeSpec>): ListTag {
            val nested =
                owner?.children.orEmpty().filter { clock(it) != null && it.createdId != null }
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
                            primitive.copy(material = value?.material ?: primitive.material),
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
            root.unresolvedOverrides?.let { put("overrides", it.copy()) }
            val children = children(root, effect.nodes)
            if (children.isNotEmpty()) put("children", children)
        }, syncOnly = false)
    }

    internal fun mesh(spec: VfxNodeSpec): Mesh? = when (spec) {
        is VfxPlaneSpec -> Mesh(BuiltInMeshIds.PLANE)
        is VfxMeshSpec -> spec.geometry.let { Mesh(it.id, it.segments, it.caps) }
        else -> null
    }

    private fun usesMesh(spec: VfxNodeSpec?) = spec is VfxPlaneSpec || spec is VfxMeshSpec

    private fun VfxProperty.isPlacement(): Boolean =
        this == VfxProperty.POSITION || this == VfxProperty.ROTATION || this == VfxProperty.SCALE || this == VfxProperty.ENABLED

    private fun surface(spec: VfxNodeSpec?, mesh: Mesh): VfxNodeSpec {
        if (!usesMesh(spec)) return checkNotNull(spec)
        val source = spec as? VfxSurfaceSpec
        val material = source?.material ?: VfxMaterialSpec()
        val tint = source?.tint ?: VfxColorValue.WHITE
        val appearance = (source as? VfxParticleRendererSpec)?.particle ?: VfxAppearance()
        val align = (source as? VfxMeshSpec)?.alignToVelocity == true
        return when (mesh.meshId) {
            BuiltInMeshIds.PLANE -> ((source as? VfxPlaneSpec)
                ?: VfxPlaneSpec(facing = VfxFacing.NONE)).copy(material = material, tint = tint, particle = appearance)

            BuiltInMeshIds.SPHERE -> VfxSphereSpec(
                material = material,
                tint = tint,
                particle = appearance,
                alignToVelocity = align,
                segments = mesh.segments
            )

            BuiltInMeshIds.CYLINDER -> VfxCylinderSpec(
                material = material,
                tint = tint,
                particle = appearance,
                alignToVelocity = align,
                segments = mesh.segments,
                caps = mesh.caps
            )

            else -> VfxCubeSpec(
                material = material,
                tint = tint,
                particle = appearance,
                alignToVelocity = align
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

internal fun SceneAddress.keyString(): String = buildString {
    append(instanceId)
    for ((name, occurrence) in importedPath) {
        append('/').append(name.length).append(':').append(name).append(':').append(occurrence)
    }
}

internal fun VfxNodeSpec.withoutLocalPlacement(): VfxNodeSpec =
    withCommon(name = "", enabled = true, transform = VfxTransform.IDENTITY, children = emptyList())
