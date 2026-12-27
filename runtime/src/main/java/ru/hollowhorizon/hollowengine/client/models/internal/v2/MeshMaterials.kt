package ru.hollowhorizon.hollowengine.client.models.internal.v2

import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.auxiliaryMaps
import ru.hollowhorizon.hollowengine.client.models.internal.specification
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.common.animation.ClipClock
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.componentSet
import ru.hollowhorizon.hollowengine.common.utils.Color

private val WHITE_MATERIAL = PbrMaterial(texture = checkNotNull(ModelTexture.parse(Mesh.WHITE_TEXTURE)))

internal fun Mesh.resolveMaterial(base: PbrMaterial = WHITE_MATERIAL): PbrMaterial =
    (this as? ClientMesh)?.binding?.resolve(this, base) ?: MeshMaterialBinding().resolve(this, base)

/** Shared by model draws, the IDE and VFX. Scene references may resolve after the mesh was attached. */
internal class MeshMaterialBinding {
    private var reference: MaterialRef? = null
    private var configured: MaterialSpec? = null
    private var catalog: Any? = null
    private var source: PbrMaterial? = null
    private var resolved: PbrMaterial? = null
    private var revision = 0

    fun invalidate() { resolved = null }

    fun resolve(mesh: Mesh, fallback: PbrMaterial): PbrMaterial {
        val ref = mesh.material
        val owner = mesh.ownerOrNull
        val slot = if (owner != null && ref is MaterialRef.Instance) {
            ref.target.resolve<MaterialInstance>(owner)?.takeIf { it.owner.componentEnabled(it.componentId) }
        } else null
        val base = slot?.let { instance ->
            instance.sceneObject?.let { ClientModelMount.ofRoot(it) }?.model?.materialSlots?.get(instance.componentId)?.source
        } ?: fallback
        val config = slot?.material ?: (ref as? MaterialRef.Inline)?.material
        val value = slot ?: mesh
        val clock = value.ownerOrNull?.componentSet?.entry(value.componentId)?.clipClock
        val name = slot?.name ?: base.name
        val previous = resolved
        if (previous != null && revision == (slot?.revision ?: 0) && reference === ref && configured === config && source === base &&
            catalog === ShaderMaterials.version && previous.name == name && previous.clipClock === clock
        ) return previous

        val spec = config ?: if (ref is MaterialRef.Resource) MaterialSpec(graph = ref.id) else base.specification()
        val next = spec.resolve(base, name, clock)
        revision = slot?.revision ?: 0
        reference = ref
        configured = config
        catalog = ShaderMaterials.version
        source = base
        resolved = next
        return next
    }
}

internal fun MaterialSpec.resolve(base: PbrMaterial, name: String = base.name, clock: ClipClock? = null): PbrMaterial {
    val location = canonical(graph)
    val definition = ShaderMaterials.read(location)?.takeIf { it.target == ShaderTarget.SURFACE }
    val defaults = definition?.state
    val effectiveTextures = buildMap {
        putAll(base.surface.textures)
        definition?.properties?.forEach { property ->
            if (property.type == ShaderType.TEXTURE && property.texture.isNotBlank()) put(property.name, property.texture)
        }
        putAll(textures)
    }
    val albedo = ModelTexture.parse(effectiveTextures[ModelProperties.ALBEDO]) ?: base.texture
    val tint = colors[ModelProperties.TINT]?.snapshot() ?: vectors[ModelProperties.TINT]?.asColor()
        ?: definition?.property(ModelProperties.TINT)?.defaults()?.asColor() ?: base.color.snapshot()
    val blend = state.blend ?: defaults?.blend ?: if (tint.a < 1f) MaterialBlend.BLEND else base.blend
    val surface = copy(
        graph = location,
        arguments = base.surface.arguments + arguments,
        colors = (base.surface.colors - vectors.keys + colors).mapValues { it.value.snapshot() },
        vectors = (base.surface.vectors - colors.keys + vectors).mapValues { it.value.toList() },
        textures = effectiveTextures,
        state = state.copy(depthWrite = state.depthWrite ?: defaults?.depthWrite),
    )
    val maps = surface.auxiliaryMaps(base.normalTexture, base.specularTexture)
    return base.copy(
        name = name,
        color = tint,
        texture = albedo,
        normalTexture = (maps[ModelProperties.NORMAL_MAP] as? ModelTexture.Resource)?.location ?: base.normalTexture,
        specularTexture = (maps[ModelProperties.SPECULAR_MAP] as? ModelTexture.Resource)?.location ?: base.specularTexture,
        maps = maps,
        doubleSided = !(state.cull ?: defaults?.cull ?: !base.doubleSided),
        blend = blend,
        depthTest = state.depthTest ?: defaults?.depthTest ?: base.depthTest,
        depthWrite = state.depthWrite ?: defaults?.depthWrite ?: (blend == MaterialBlend.OPAQUE),
        alphaCutoff = state.alphaCutoff ?: defaults?.alphaCutoff ?: base.alphaCutoff,
        castShadow = state.castShadow ?: defaults?.castShadow ?: base.castShadow,
        surface = surface,
        clipClock = clock,
    )
}

private fun List<Float>.asColor() = if (size in 3..4) Color(this[0], this[1], this[2], getOrElse(3) { 1f }) else null
