package ru.hollowhorizon.hollowengine.client.shadergraph

import ru.hollowhorizon.hollowengine.client.shadergraph.ModelProperties.channel

/** [parameters] configure the imported channel whenever the graph actually reads [source]. */
class SurfaceField(
    val name: String,
    val type: ShaderType,
    vararg values: Float,
    val source: ShaderInput? = null,
    val color: Boolean = false,
    val parameters: List<ShaderGraphProperty> = emptyList(),
) {
    val default = values.toList()
    init {
        require(type.isVector && type.width == values.size && (source == null || source.type == type))
        require(source != null || parameters.isEmpty()) { "A model channel needs an input source" }
    }
}

typealias SurfaceValues = (key: String, fallback: String) -> String

/** A node describes its inputs and editor preview. The current pipeline provides its rendering implementation. */
class SurfaceShading(
    val fields: List<SurfaceField>,
    val linear: Boolean,
    val module: () -> String = { "" },
    val parameters: List<ShaderGraphProperty> = emptyList(),
    val preview: (SurfaceValues) -> String,
) {
    init {
        require(fields.map { it.name }.toSet().size == fields.size)
    }
}

private val baseParameters = listOf(ModelProperties.albedo, ModelProperties.tint)
internal fun surfaceFields(vararg shading: SurfaceField) = listOf(
    SurfaceField("BaseColor", ShaderType.VEC3, 1f, 1f, 1f, source = ShaderInput.BASE_COLOR,
        color = true, parameters = baseParameters),
    SurfaceField("Alpha", ShaderType.FLOAT, 1f, source = ShaderInput.BASE_ALPHA, parameters = baseParameters),
    *shading,
    SurfaceField("Emission", ShaderType.VEC3, 0f, 0f, 0f, source = ShaderInput.BASE_EMISSION, color = true,
        parameters = listOf(
            channel(ModelProperties.EMISSION, "emission", ShaderType.COLOR, 0f, 0f, 0f, 1f),
            channel(ModelProperties.EMISSION_STRENGTH, "emission", ShaderType.FLOAT,
                ModelProperties.DEFAULT_EMISSION_STRENGTH, min = 0f),
            channel(ModelProperties.EMISSION_MAP, "emission", ShaderType.TEXTURE),
        )),
    SurfaceField("AlphaCutoff", ShaderType.FLOAT, 0f, source = ShaderInput.BASE_CUTOFF),
)

internal val baseSurfaceInputs: Map<String, ShaderInput> get() = buildMap {
    for (node in ShaderNodeTypes.all) {
        val model = node.shading ?: continue
        for (field in model.fields) {
            val channel = field.source ?: continue
            val previous = put(field.name, channel)
            require(previous == null || previous == channel) { "Conflicting model channel: ${field.name}" }
        }
    }
}

internal val baseSurfaceNode = shaderNode(ShaderNodeLibrary.BASE_SURFACE, ShaderNodeCategory.INPUT) {
    noPreview()
    output("Surface", ShaderPinType.BUNDLE) { error("Unresolved base surface") }
}

internal val unlitNode = shaderNode(ShaderNodeLibrary.UNLIT, ShaderNodeCategory.SHADING) {
    option("color_space", "linear", "srgb")
    shading(SurfaceShading(surfaceFields(), linear = false) { value ->
        val color = value(SurfaceOutputs.COLOR, "vec3(1.0)")
        val alpha = value(SurfaceOutputs.ALPHA, "1.0")
        val emission = value(SurfaceOutputs.EMISSION, "vec3(0.0)")
        val cutoff = value(SurfaceOutputs.ALPHA_CLIP, "0.0")
        "sg_surface($color, $alpha, $emission, $cutoff)"
    })
}

internal fun surfaceOutputKey(key: String) = when (key) {
    "BaseColor" -> SurfaceOutputs.COLOR
    "AlphaCutoff" -> SurfaceOutputs.ALPHA_CLIP
    else -> key
}

internal fun surfaceFieldKey(key: String) = when (key) {
    SurfaceOutputs.COLOR -> "BaseColor"
    SurfaceOutputs.ALPHA_CLIP -> "AlphaCutoff"
    else -> key
}
