package ru.hollowhorizon.hollowengine.common.vfx

import kotlinx.serialization.SerialName
import net.minecraft.nbt.TagParser
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.migration.LegacyVfxMigration
import ru.hollowhorizon.hollowengine.common.scene.pose.authoredLocalTransform
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerDegreesXyz
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import java.util.*
import kotlin.reflect.full.findAnnotation

internal object VfxBranch {
    internal val settingsId = bindingId("settings")
    internal val meshId = bindingId("mesh")

    fun read(bytes: ByteArray): ScenePrefab {
        if (ScenePrefab.isBinaryNbt(bytes)) return LegacyVfxMigration.migrateLegacyPrefab(ScenePrefab.read(bytes))
        val text = bytes.decodeToString().removePrefix("\uFEFF")
        val snbt = if (text.isBlank()) null else runCatching { TagParser.parseTag(text) }.getOrNull()
        if (snbt != null && (snbt.isEmpty || snbt.contains("ops") || snbt.contains("contents") || snbt.contains("base"))) {
            return LegacyVfxMigration.migrateLegacyPrefab(ScenePrefab.readTag(snbt))
        }
        return LegacyVfxMigration.readLegacyPrefab(bytes, text)
    }

    fun children(root: SceneObject): List<SceneObject> = root.children

    fun drawsMesh(node: SceneObject, binding: UUID): Boolean =
        usesMesh(settings(node)) && meshBinding(node) == binding

    fun meshBinding(node: SceneObject): UUID? = node.components.entries.firstOrNull { it.value is Mesh }?.key

    internal fun settingsBinding(node: SceneObject): UUID? =
        node.components.entries.firstOrNull { it.value is VfxNodeSpec }?.key

    internal fun settings(node: SceneObject): VfxNodeSpec? =
        settingsBinding(node)?.let { node.component(it) as? VfxNodeSpec }

    fun settingsEnabled(node: SceneObject): Boolean = settingsBinding(node)?.let(node::componentEnabled) ?: true

    internal fun nodeTransform(node: SceneObject): VfxTransform {
        val pose = node.authoredLocalTransform
        return VfxTransform(Vec3f(pose.translation), pose.rotation.eulerDegreesXyz(), Vec3f(pose.scale))
    }

    internal fun surfaceSpec(node: SceneObject): VfxNodeSpec? {
        val spec = settings(node) ?: return null
        val mesh = node.components.values.firstNotNullOfOrNull { it as? Mesh }
        return if (mesh != null && usesMesh(spec)) surface(spec, mesh) else spec
    }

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
