package ru.hollowhorizon.hollowengine.client.models.internal.v2

import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.client.models.gltf.resolveEmbeddedTextures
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
import ru.hollowhorizon.hollowengine.common.scene.resolveOwner
import ru.hollowhorizon.hollowengine.common.utils.Color

private val WHITE_MATERIAL = PbrMaterial(texture = checkNotNull(ModelTexture.parse(Mesh.WHITE_TEXTURE)))

internal fun Mesh.resolveMaterial(base: PbrMaterial = WHITE_MATERIAL): PbrMaterial =
    checkNotNull(resolvePass(base, material, 0))

internal fun Mesh.instanceEntry(ref: MaterialRef) = (ref as? MaterialRef.Instance)?.target?.let { target ->
    ownerOrNull?.resolveOwner(target.node)?.componentSet?.entry(target.id)?.takeIf { it.enabled }
}

internal fun Mesh.resolvePass(base: PbrMaterial, ref: MaterialRef, pass: Int): PbrMaterial? {
    val owner = ownerOrNull
    val entry = instanceEntry(ref)
    val instance = entry?.data as? MaterialInstance
    if (pass != 0 && ref is MaterialRef.Instance && instance == null) return null
    if (instance != null) {
        val mount = instance.sceneObject?.let { ClientModelMount.ofRoot(it) }
        val imported = mount?.model?.importedMaterials?.get(instance.componentId)
        if (mount != null && imported != null) {
            val shared = mount.materialBindings.getOrPut(instance.componentId, ::MeshMaterialBinding)
            return shared.resolve(imported, instance, null, entry.clipClock)
        }
    }

    val binding = (this as? ClientMesh)?.materialBinding(pass) ?: MeshMaterialBinding()
    val clock = if (instance != null) entry.clipClock else owner?.componentSet?.entry(componentId)?.clipClock
    return binding.resolve(base, instance, ref, clock, instance?.sceneObject ?: sceneObject)
}

/** Shared by model draws, the IDE and VFX. Scene references may resolve after the mesh was attached. */
internal class MeshMaterialBinding {
    private var reference: MaterialRef? = null
    private var configured: MaterialSpec? = null
    private var catalog: Any? = null
    private var source: PbrMaterial? = null
    private var sourceClock: ClipClock? = null
    private var textureOwner: SceneObject? = null
    private var resolved: PbrMaterial? = null
    private var revision = 0

    fun resolve(
        base: PbrMaterial, instance: MaterialInstance?, ref: MaterialRef?, clock: ClipClock?,
        owner: SceneObject? = instance?.sceneObject,
    ): PbrMaterial {
        val config = instance?.material ?: (ref as? MaterialRef.Inline)?.material
        val name = instance?.name ?: base.name
        val previous = resolved
        if (previous != null && revision == (instance?.revision ?: 0) && reference === ref && configured === config && source === base &&
            catalog === ShaderMaterials.programVersion && previous.name == name && sourceClock === clock && textureOwner === owner
        ) return previous

        val spec = config ?: if (ref is MaterialRef.Resource) MaterialSpec(graph = ref.id) else base.specification()
        val next = spec.resolve(base, name, clock, owner)
        textureOwner = owner
        revision = instance?.revision ?: 0
        reference = ref
        configured = config
        catalog = ShaderMaterials.programVersion
        source = base
        sourceClock = clock
        resolved = next
        return next
    }
}

internal fun MaterialSpec.resolve(
    base: PbrMaterial, name: String = base.name, clock: ClipClock? = null, owner: SceneObject? = null,
): PbrMaterial {
    val location = canonical(graph)
    val definition = ShaderMaterials.read(location)?.takeIf { it.target == ShaderTarget.SURFACE }
    val defaults = definition?.state
    val surface = resolveParameters(location, base, definition)
    val albedo = ModelTexture.parse((surface.textures[ModelProperties.ALBEDO] as? TextureSource.Asset)?.location) ?: base.texture
    val tint = surface.colors[ModelProperties.TINT] ?: surface.vectors[ModelProperties.TINT]?.asColor() ?: base.color.snapshot()
    val blend = state.blend ?: defaults?.blend ?: if (tint.a < 1f) MaterialBlend.BLEND else base.blend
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
        blendFromTexture = base.blendFromTexture && state.blend == null && defaults?.blend == null,
        depthTest = state.depthTest ?: defaults?.depthTest ?: base.depthTest,
        depthWrite = state.depthWrite ?: defaults?.depthWrite ?: (blend == MaterialBlend.OPAQUE),
        alphaCutoff = state.alphaCutoff ?: defaults?.alphaCutoff ?: base.alphaCutoff,
        castShadow = state.castShadow ?: defaults?.castShadow ?: base.castShadow,
        hasSurface = definition?.hasSurface ?: true,
        hasVolume = definition?.hasVolume ?: false,
        hasVertexOffset = definition?.hasVertexOffset() ?: false,
        surface = surface,
        textureOwner = owner?.takeIf { surface.textures.values.any { it is TextureSource.Output } },
        clipClock = clock?.takeIf {
            ShaderMaterials.inspect(location)?.inputs?.contains(ShaderInput.TIME) == true ||
                definition?.hasVolume == true && ShaderMaterials.inspectVolume(location)?.inputs?.contains(ShaderInput.TIME) == true
        },
    )
}

/** Published properties own their defaults. Blank texture slots keep the model's image. */
private fun MaterialSpec.resolveParameters(location: String, imported: PbrMaterial, definition: ShaderGraph?): MaterialSpec {
    val base = imported.surface
    val scalars = base.arguments.toMutableMap()
    val tints = base.colors.mapValuesTo(linkedMapOf()) { it.value.snapshot() }
    val values = base.vectors.mapValuesTo(linkedMapOf()) { it.value.toList() }
    val images = base.textures.toMutableMap()
    scalars.putAll(arguments)
    images.putAll(textures.resolveEmbeddedTextures { key ->
        when (key) {
            ModelProperties.ALBEDO -> imported.texture.reference?.let(TextureSource::Asset)
            ModelProperties.NORMAL_MAP -> TextureSource.Asset(imported.normalTexture.toString())
            else -> base.textures[key]
        }
    })
    for ((key, vector) in vectors) {
        tints.remove(key)
        values[key] = vector.toList()
    }
    for ((key, color) in colors) {
        values.remove(key)
        tints[key] = color.snapshot()
    }
    for (property in definition?.properties.orEmpty()) {
        val key = property.name
        val type = property.type
        if (type != ShaderType.TEXTURE) images.remove(key)
        if (type != ShaderType.FLOAT) scalars.remove(key)
        values.remove(key)
        tints.remove(key)
        when (type) {
            ShaderType.TEXTURE -> if (key !in textures && property.texture.isNotBlank()) images[key] = TextureSource.Asset(property.texture)
            ShaderType.FLOAT -> scalars[key] = arguments[key] ?: vectors[key]?.singleOrNull() ?: property.default.firstOrNull() ?: 0f
            ShaderType.COLOR, ShaderType.VEC2, ShaderType.VEC3, ShaderType.VEC4 -> {
                val color = colors[key]?.takeIf { type.width >= 3 }
                val vector = vectors[key]?.takeIf { it.size == type.width }
                when {
                    color != null -> tints[key] = color.snapshot()
                    vector != null -> values[key] = vector.toList()
                    type == ShaderType.COLOR -> tints[key] = checkNotNull(property.defaults().asColor())
                    else -> values[key] = property.defaults()
                }
            }
            ShaderType.BUNDLE, ShaderType.BSDF, ShaderType.VOLUME -> Unit
        }
    }
    return copy(
        graph = location,
        arguments = scalars,
        colors = tints,
        vectors = values,
        textures = images,
        state = state.copy(depthWrite = state.depthWrite ?: definition?.state?.depthWrite),
    )
}

private fun List<Float>.asColor() = if (size in 3..4) Color(this[0], this[1], this[2], getOrElse(3) { 1f }) else null
