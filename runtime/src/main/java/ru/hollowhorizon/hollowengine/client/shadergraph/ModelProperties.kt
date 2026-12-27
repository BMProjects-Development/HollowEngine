package ru.hollowhorizon.hollowengine.client.shadergraph

/** Model channels are supplied by the mesh even when the graph declares no custom parameters. */
internal object ModelProperties {
    const val ALBEDO = "Albedo"
    const val TINT = "Tint"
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

    private fun channel(key: String, type: ShaderType, vararg values: Float) =
        ShaderGraphProperty(key, type, values.toList(), label = "hollowengine.gui.material_ref.$key")

    val channels = listOf(
        channel(ALBEDO, ShaderType.TEXTURE),
        channel(TINT, ShaderType.COLOR, 1f, 1f, 1f, 1f),
        channel(NORMAL_MAP, ShaderType.TEXTURE),
        channel(NORMAL_SCALE, ShaderType.FLOAT, DEFAULT_NORMAL_SCALE),
        channel(SPECULAR_MAP, ShaderType.TEXTURE),
        channel(METALLIC_ROUGHNESS_MAP, ShaderType.TEXTURE),
        channel(METALLIC, ShaderType.FLOAT, DEFAULT_METALLIC),
        channel(ROUGHNESS, ShaderType.FLOAT, DEFAULT_ROUGHNESS),
        channel(OCCLUSION_MAP, ShaderType.TEXTURE),
        channel(OCCLUSION_STRENGTH, ShaderType.FLOAT, DEFAULT_OCCLUSION_STRENGTH),
        channel(EMISSION_MAP, ShaderType.TEXTURE),
        channel(EMISSION, ShaderType.COLOR, 0f, 0f, 0f, 1f),
        channel(EMISSION_STRENGTH, ShaderType.FLOAT, DEFAULT_EMISSION_STRENGTH),
    )

    /** Only the inspector needs a combined view. Shader inputs still come from the compiled graph. */
    fun forInspector(graph: ShaderGraph): ShaderGraph {
        require(graph.target == ShaderTarget.SURFACE)
        val declared = graph.properties.mapTo(hashSetOf()) { it.name }
        return graph.copy(properties = graph.properties + channels.filterNot { it.name in declared })
    }
}

internal fun ShaderGraph.hasVertexOffset(): Boolean {
    if (target != ShaderTarget.SURFACE) return false
    val output = nodes.firstOrNull {
        it.type == ShaderNodeLibrary.MATERIAL_OUTPUT || it.type == ShaderNodeLibrary.SURFACE_OUTPUT
    } ?: return false
    return SurfaceOutputs.VERTEX_OFFSET in output.values || linkInto(output.id, SurfaceOutputs.VERTEX_OFFSET) != null
}
