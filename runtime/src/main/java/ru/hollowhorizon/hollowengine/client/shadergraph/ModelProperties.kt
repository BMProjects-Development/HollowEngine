package ru.hollowhorizon.hollowengine.client.shadergraph

import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture
import ru.hollowhorizon.hollowengine.client.models.internal.hasNormalMap
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec

/** Keys shared by model importers, draw bindings and material instances. */
internal object ModelProperties {
    const val ALBEDO = MaterialSpec.ALBEDO
    const val TINT = "Tint"
    const val ENVIRONMENT_MAP = "EnvironmentMap"
    const val NORMAL_MAP = "NormalMap"
    const val SPECULAR_MAP = "SpecularMap"
    const val METALLIC_ROUGHNESS_MAP = "MetallicRoughnessMap"
    const val OCCLUSION_MAP = "OcclusionMap"
    const val EMISSION_MAP = "EmissionMap"
    const val NORMAL_SCALE = "NormalScale"
    const val METALLIC = "Metallic"
    const val ROUGHNESS = "Roughness"
    const val OCCLUSION_STRENGTH = "OcclusionStrength"
    const val EMISSION = "Emission"
    const val EMISSION_STRENGTH = "EmissionStrength"

    const val DEFAULT_METALLIC = 0f
    const val DEFAULT_ROUGHNESS = 0.5f
    const val DEFAULT_NORMAL_SCALE = 1f
    const val DEFAULT_OCCLUSION_STRENGTH = 1f
    const val DEFAULT_EMISSION_STRENGTH = 1f

    val albedo = channel(ALBEDO, "base", ShaderType.TEXTURE)
    val tint = channel(TINT, "base", ShaderType.COLOR, 1f, 1f, 1f, 1f)

    fun channel(
        name: String, group: String, type: ShaderType, vararg values: Float,
        min: Float? = null, max: Float? = null, step: Float? = null, requiredTexture: String? = null,
    ) = ShaderGraphProperty(
        name, type, values.toList(), label = "hollowengine.gui.material_ref.$name",
        group = "hollowengine.gui.shadergraph.material_group.$group", min = min, max = max, step = step,
        requiredTexture = requiredTexture,
    )
}

/** A blank override suppresses a sampler except when the mesh itself provides its fallback. */
internal fun ShaderGraph.missingModelTexture(
    parameter: ShaderGraphProperty, textures: Map<String, TextureSource>, defaults: MaterialSpec?,
): ShaderGraphProperty? {
    val sampler = parameter.requiredTexture?.let(::property) ?: return null
    val source = textures[sampler.name] ?: TextureSource.Asset(sampler.texture)
    if (source is TextureSource.Output) return null
    val image = ModelTexture.parse((source as TextureSource.Asset).location)
    val available = when (sampler.name) {
        ModelProperties.NORMAL_MAP -> (image ?: ModelTexture.parse((defaults?.textures?.get(sampler.name) as? TextureSource.Asset)?.location)).hasNormalMap()
        else -> image != null && image != ModelTexture.MISSING
    }
    return sampler.takeUnless { available }
}

internal fun ShaderMaterials.modelParameters(path: String, defaults: MaterialSpec?): List<ShaderGraphProperty> =
    read(path)?.takeIf { it.target == ShaderTarget.SURFACE }?.modelParameters(inspect(path), defaults, inspectVolume(path)).orEmpty()

/** Include draw-time bounds and condition drivers even when no shader uniform reads them directly. */
private fun ShaderGraph.parameterNames(code: ShaderGraphCode, other: Collection<String>): Set<String> = buildSet {
    fun include(name: String) {
        if (add(name)) property(name)?.conditions?.forEach { include(it.property) }
    }
    code.properties.forEach { include(it.name) }
    other.forEach(::include)
}

internal fun ShaderGraph.volumeParameterNames(code: ShaderGraphCode): Set<String> = parameterNames(code, buildList {
    (volumeThickness as? ShaderScalar.Property)?.let { add(it.property.name) }
    if (ShaderInput.MAIN_TEXTURE in code.inputs) add(ModelProperties.ALBEDO)
    add(ModelProperties.TINT)
})

/** Published properties own their keys. Imported channels only follow inputs read by a live branch. */
internal fun ShaderGraph.modelParameters(
    code: ShaderGraphCode?, defaults: MaterialSpec?, volume: ShaderGraphCode? = null, surfaceOnly: Boolean = false,
): List<ShaderGraphProperty> {
    if (code == null) return properties
    val parameters = linkedMapOf<String, ShaderGraphProperty>()
    val imported = if (surfaceOnly && hasVolume) mutableSetOf<String>() else null
    for (property in properties) {
        parameters[property.name] = if (property.type == ShaderType.TEXTURE && property.texture.isBlank())
            property.inherited(defaults) else property
    }
    fun include(property: ShaderGraphProperty) {
        imported?.add(property.name)
        parameters.getOrPut(property.name) { property.inherited(defaults) }
    }
    if (ShaderInput.MAIN_TEXTURE in code.inputs || ShaderInput.MAIN_TEXTURE in volume?.inputs.orEmpty()) include(ModelProperties.albedo)
    if (ShaderInput.COLOR in code.inputs || volume != null) include(ModelProperties.tint)
    val active = code.shading?.let { ShaderNodeTypes.of(it)?.shading }
    val channels = linkedMapOf<ShaderInput, SurfaceField>()
    fun collect(shading: SurfaceShading) {
        for (field in shading.fields) {
            val source = field.source ?: continue
            if (source in code.inputs && field.parameters.isNotEmpty()) channels.putIfAbsent(source, field)
        }
    }
    active?.let(::collect)
    for (node in ShaderNodeTypes.all) node.shading?.let(::collect)
    val fields = channels.values.flatMap { it.parameters }
    fields.asReversed().distinctBy { it.name }.asReversed().forEach(::include)
    active?.parameters?.forEach(::include)
    if (imported != null) parameters.keys.retainAll(parameterNames(code, imported))
    return parameters.values.toList()
}

private fun ShaderGraphProperty.inherited(source: MaterialSpec?): ShaderGraphProperty {
    if (source == null) return this
    if (type == ShaderType.TEXTURE) return (source.textures[name] as? TextureSource.Asset)?.let { copy(texture = it.location) } ?: this
    val color = source.colors[name]
    val values = when {
        color != null -> listOf(color.r, color.g, color.b, color.a)
        name in source.vectors -> source.vectors.getValue(name)
        name in source.arguments -> listOf(source.arguments.getValue(name))
        else -> return this
    }
    return copy(default = values)
}

internal fun ShaderGraph.hasVertexOffset(): Boolean {
    if (target != ShaderTarget.SURFACE) return false
    val output = nodes.firstOrNull {
        it.type == ShaderNodeLibrary.MATERIAL_OUTPUT || it.type == ShaderNodeLibrary.SURFACE_OUTPUT
    } ?: return false
    return SurfaceOutputs.VERTEX_OFFSET in output.values || linkInto(output.id, SurfaceOutputs.VERTEX_OFFSET) != null
}
