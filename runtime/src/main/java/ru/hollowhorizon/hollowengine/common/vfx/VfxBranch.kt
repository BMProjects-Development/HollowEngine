package ru.hollowhorizon.hollowengine.common.vfx

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerDegreesXyz
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import java.util.*
import kotlin.reflect.KClass
import kotlin.reflect.full.findAnnotation

internal object VfxBranch {
    internal val settingsId = bindingId("settings")
    internal val meshId = bindingId("mesh")

    fun requiresOwnNode(type: KClass<*>): Boolean =
        type != Decal::class && VfxNodeSpec::class.java.isAssignableFrom(type.java)

    fun drawsMesh(node: SceneObject, binding: UUID): Boolean = renderedMeshBinding(node) == binding

    fun renderedMeshBinding(node: SceneObject): UUID? =
        if (usesMesh(settings(node))) meshBinding(node) else null

    fun meshBinding(node: SceneObject): UUID? = node.components.entries.firstOrNull { it.value is Mesh }?.key

    internal fun settingsBinding(node: SceneObject): UUID? {
        val components = node.components
        if (components[settingsId] is VfxNodeSpec) return settingsId
        return components.entries.firstOrNull { (_, value) ->
            value is VfxNodeSpec && (value !is Decal || node.isTemplate)
        }?.key
    }

    internal fun settings(node: SceneObject): VfxNodeSpec? =
        settingsBinding(node)?.let { node.component(it) as? VfxNodeSpec }

    fun settingsEnabled(node: SceneObject): Boolean = settingsBinding(node)?.let(node::componentEnabled) ?: true

    internal fun nodeTransform(node: SceneObject): VfxTransform {
        val pose = node.localTransform
        return VfxTransform(Vec3f(pose.translation), pose.rotation.eulerDegreesXyz(), Vec3f(pose.scale))
    }

    internal fun surfaceSpec(node: SceneObject): VfxNodeSpec? {
        val spec = settings(node) ?: return null
        val mesh = node.components.values.firstNotNullOfOrNull { it as? Mesh } ?: return spec
        return when (spec) {
            is VfxPlaneSpec -> surface(spec, mesh)
            is VfxMeshSpec -> surface(spec, mesh)
            else -> spec
        }
    }

    internal fun defaultNodeName(spec: VfxNodeSpec): String {
        val idPath = ComponentRegistry.idFor(spec::class)?.path?.substringAfterLast('/')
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

    private fun <S> surface(source: S, mesh: Mesh): VfxNodeSpec where S : VfxSurfaceSpec, S : VfxParticleRendererSpec {
        val material = source.material
        val tint = source.tint
        val appearance = source.particle
        val align = (source as? VfxMeshSpec)?.alignToVelocity == true
        return when (mesh.meshId) {
            BuiltInMeshIds.PLANE -> VfxPlaneSpec(
                material = material,
                tint = tint,
                facing = (source as? VfxPlaneSpec)?.facing ?: VfxFacing.NONE,
                facingAxis = (source as? VfxPlaneSpec)?.facingAxis ?: Vec3f.Y_AXIS,
                particle = appearance,
            )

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
    if (owner != null) append(owner).append('@')
    if (relative) append("~")
    for (segment in path) {
        append('/').append(segment.length).append(':').append(segment)
    }
}
