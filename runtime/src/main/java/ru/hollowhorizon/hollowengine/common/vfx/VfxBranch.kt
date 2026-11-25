package ru.hollowhorizon.hollowengine.common.vfx

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.nbt.TagParser
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorHidden
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.migration.LegacyVfxMigration
import ru.hollowhorizon.hollowengine.common.scripting.annotations.Attach
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerDegreesXyz
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import java.util.*
import kotlin.reflect.full.findAnnotation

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

    internal fun clockBinding(root: SceneObject): Pair<UUID, VfxComponent>? =
        root.components.entries.firstNotNullOfOrNull { (id, value) ->
            (value as? VfxComponent)?.let { id to it }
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

    fun meshBinding(node: SceneObject): UUID? = node.components.entries.firstOrNull { it.value is Mesh }?.key

    internal fun settingsBinding(node: SceneObject): UUID? =
        node.components.entries.firstOrNull { it.value is VfxNodeSpec }?.key

    internal fun settings(node: SceneObject): VfxNodeSpec? =
        settingsBinding(node)?.let { node.component(it) as? VfxNodeSpec }

    fun settingsEnabled(node: SceneObject): Boolean = settingsBinding(node)?.let(node::componentEnabled) ?: true

    internal fun nodeTransform(node: SceneObject): VfxTransform {
        val pose = node.localTransform
        return VfxTransform(Vec3f(pose.translation), pose.rotation.eulerDegreesXyz(), Vec3f(pose.scale))
    }

    internal fun surfaceSpec(node: SceneObject): VfxNodeSpec? {
        val spec = settings(node) ?: return null
        val mesh = node.components.values.firstNotNullOfOrNull { it as? Mesh }
        return if (mesh != null && usesMesh(spec)) surface(spec, mesh) else spec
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
            surfaceSpec(node)?.let { addAll(it.expressions()) }
            children(node).forEach(::visit)
        }
        children(root).forEach(::visit)
        clock(root)?.timeline?.sections?.forEach { addAll(it.conditions()) }
    }.filter { it.isNotBlank() }.distinct()

    internal fun defaultNodeName(spec: VfxNodeSpec): String {
        val idPath = ComponentDescriptorRegistry.idFor(spec::class)?.path?.substringAfterLast('/')
            ?: spec::class.findAnnotation<SerialName>()?.value?.substringAfterLast('/')
        val raw = idPath?.replace('_', ' ')
            ?: spec::class.simpleName.orEmpty().removePrefix("Vfx").removeSuffix("Spec")
        return raw.split(' ').filter { it.isNotBlank() }
            .joinToString(" ") { word -> word.replaceFirstChar(Char::uppercaseChar) }
            .ifBlank { "Node" }
    }

    internal fun defaultTransform(spec: VfxNodeSpec): VfxTransform = when (spec) {
        is VfxSkySpec -> VfxTransform(position = Vec3f(0f, 200f, 0f))
        else -> VfxTransform.IDENTITY
    }

    internal fun defaultChildren(spec: VfxNodeSpec): List<Pair<String, () -> VfxNodeSpec>> = when (spec) {
        is VfxEmitterSpec -> listOf("Plane" to { VfxPlaneSpec() })
        else -> emptyList()
    }

    internal fun singleNodePrefab(spec: VfxNodeSpec, name: String = defaultNodeName(spec)): ScenePrefab =
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("effect")
            root.attach(VfxComponent(), id = clockId)
            val node = root.create(name.ifBlank { "Node" })
            defaultTransform(spec).let { t ->
                node.localTransform.setCompositionOf(t.position, eulerRotationXyz(t.rotation), t.scale)
            }
            node.attach(spec, id = settingsId)
            mesh(spec)?.let { node.attach(it, id = meshId) }
            for ((childName, childSpecFactory) in defaultChildren(spec)) {
                val child = node.create(childName)
                val childSpec = childSpecFactory()
                child.attach(childSpec, id = settingsId)
                mesh(childSpec)?.let { child.attach(it, id = meshId) }
            }
            ScenePrefab.capture(root)
        }

    internal fun mesh(spec: VfxNodeSpec?): Mesh? = when (spec) {
        is VfxPlaneSpec -> Mesh(BuiltInMeshIds.PLANE)
        is VfxMeshSpec -> spec.geometry.let { Mesh(it.id, it.segments, it.caps) }
        else -> null
    }

    private fun usesMesh(spec: VfxNodeSpec?) = spec is VfxPlaneSpec || spec is VfxMeshSpec

    private fun surface(spec: VfxNodeSpec, mesh: Mesh): VfxNodeSpec {
        if (!usesMesh(spec)) return spec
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
                segments = mesh.segments,
            )

            BuiltInMeshIds.CYLINDER -> VfxCylinderSpec(
                material = material,
                tint = tint,
                particle = appearance,
                alignToVelocity = align,
                segments = mesh.segments,
                caps = mesh.caps,
            )

            else -> VfxCubeSpec(
                material = material,
                tint = tint,
                particle = appearance,
                alignToVelocity = align,
            )
        }
    }

    private fun bindingId(name: String): UUID = UUID.nameUUIDFromBytes("hollowengine:vfx/$name".encodeToByteArray())
}

internal fun SceneAddress.keyString(): String = buildString {
    append(instanceId)
    for ((name, occurrence) in importedPath) {
        append('/').append(name.length).append(':').append(name).append(':').append(occurrence)
    }
}
