package ru.hollowhorizon.hollowengine.common.vfx

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshSource
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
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

    internal fun particlePlane(path: List<String> = emptyList()) = listOf(
        ComponentConfig.of<Mesh>()
            .with(Mesh::source, MeshSource.Procedural(BuiltInMeshIds.PLANE.toString()))
            .with(Mesh::material, MaterialRef.Inline(particleMaterial()))
            .operation(path, meshId),
        ComponentConfig.of<ParticleAppearance>()
            .with(ParticleAppearance::facing, VfxFacing.CAMERA)
            .with(ParticleAppearance::particle, VfxAppearance())
            .operation(path, settingsId),
    )

    internal fun singleNodePrefab(config: ComponentConfig, transform: VfxTransform): ScenePrefab {
        val pose = TrsTransformF().setCompositionOf(transform.position, eulerRotationXyz(transform.rotation), transform.scale)
        return ScenePrefab.of(ops = buildList {
            add(config.operation(emptyList(), settingsId))
            if (config.isType<VfxEmitterSpec>()) {
                val name = BuiltInMeshIds.PLANE.path.replaceFirstChar(Char::uppercaseChar)
                add(PrefabOp.AddNode(name = name))
                addAll(particlePlane(listOf(name)))
            }
        }).placed(pose, true)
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
