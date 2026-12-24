package ru.hollowhorizon.hollowengine.common.vfx

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshSource
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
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
        VfxNodeSpec::class.java.isAssignableFrom(type.java) && !VfxAttachment::class.java.isAssignableFrom(type.java)

    fun drawsMesh(node: SceneObject, binding: UUID): Boolean = renderedMeshBinding(node) == binding

    fun renderedMeshBinding(node: SceneObject): UUID? =
        settingsBinding(node)?.let(node::component)?.takeIf { it.hasComponentType<VfxPlaneSpec>() || it.hasComponentType<VfxMeshSpec>() }
            ?.let { meshBinding(node) }

    fun meshBinding(node: SceneObject): UUID? = node.components.entries.firstOrNull { it.value.hasComponentType<Mesh>() }?.key

    internal fun settingsBinding(node: SceneObject): UUID? {
        val components = node.components
        if (components[settingsId]?.hasComponentType<VfxNodeSpec>() == true) return settingsId
        return components.entries.firstOrNull { (_, value) ->
            value.hasComponentType<VfxNodeSpec>() && (!value.hasComponentType<VfxAttachment>() || node.isTemplate)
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

    internal fun defaultNodeName(spec: VfxNodeSpec) = defaultNodeName(spec::class)

    internal fun defaultNodeName(type: KClass<*>): String {
        val idPath = ComponentRegistry.idFor(type)?.path?.substringAfterLast('/')
            ?: type.findAnnotation<SerialName>()?.value?.substringAfterLast('/')
        val raw = idPath?.replace('_', ' ')
            ?: type.simpleName.orEmpty().removePrefix("Vfx").removeSuffix("Spec")
        return raw.split(' ').filter { it.isNotBlank() }
            .joinToString(" ") { word -> word.replaceFirstChar(Char::uppercaseChar) }
            .ifBlank { "Node" }
    }

    internal fun defaultTransform(spec: VfxNodeSpec) = defaultTransform(spec::class)

    private fun defaultTransform(type: KClass<*>): VfxTransform = when (type) {
        VfxSkySpec::class -> VfxTransform(position = Vec3f(0f, 200f, 0f))
        else -> VfxTransform.IDENTITY
    }

    internal fun singleNodePrefab(descriptor: ComponentType<*>) =
        singleNodePrefab(ComponentConfig(descriptor), defaultTransform(descriptor.type))

    internal fun meshSource(config: ComponentConfig): MeshSource.Procedural? {
        val shape = when (config.type.type) {
            VfxPlaneSpec::class -> BuiltInMeshIds.PLANE
            VfxCubeSpec::class -> BuiltInMeshIds.CUBE
            VfxSphereSpec::class -> BuiltInMeshIds.SPHERE
            VfxCylinderSpec::class -> BuiltInMeshIds.CYLINDER
            else -> return null
        }
        val source = MeshSource.Procedural(shape.toString())
        return when (config.type.type) {
            VfxSphereSpec::class -> source.copy(segments = config["segments"] as? Int ?: source.segments)
            VfxCylinderSpec::class -> source.copy(segments = config["segments"] as? Int ?: source.segments,
                caps = config["caps"] as? Boolean ?: source.caps)
            else -> source
        }
    }

    internal fun singleNodePrefab(config: ComponentConfig, transform: VfxTransform): ScenePrefab {
        val pose = TrsTransformF().setCompositionOf(transform.position, eulerRotationXyz(transform.rotation), transform.scale)
        return ScenePrefab.of(ops = buildList {
            fun node(config: ComponentConfig, path: List<String>) {
                add(config.operation(path, settingsId))
                val source = meshSource(config) ?: return
                add(ComponentConfig.of<Mesh>().with("source", source).operation(path, meshId))
            }
            node(config, emptyList())
            if (config.isType<VfxEmitterSpec>()) {
                val name = defaultNodeName(VfxPlaneSpec::class)
                add(PrefabOp.AddNode(name = name))
                node(ComponentConfig.of<VfxPlaneSpec>(), listOf(name))
            }
        }).placed(pose, true)
    }

    internal fun mesh(spec: VfxNodeSpec?): Mesh? = when (spec) {
        is VfxPlaneSpec -> Mesh(BuiltInMeshIds.PLANE)
        is VfxMeshSpec -> spec.geometry.let { Mesh(it.id, it.segments, it.caps) }
        else -> null
    }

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
