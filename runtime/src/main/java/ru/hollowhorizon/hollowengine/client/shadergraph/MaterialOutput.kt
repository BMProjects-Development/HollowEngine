package ru.hollowhorizon.hollowengine.client.shadergraph

import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.MATERIAL_OUTPUT
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.SURFACE_OUTPUT
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.UNLIT
import ru.hollowhorizon.hollowengine.client.shadergraph.SurfaceOutputs.VERTEX_OFFSET

internal val materialOutputKeys = setOf("Surface", "Volume", VERTEX_OFFSET)

/** Before volume shading, a material could publish a custom field called Volume. Preserve its links. */
internal val ShaderGraphNode.hasVolumeExport: Boolean get() = fields.any { it.name == "Volume" }

/** Surface v1 wrote display colors directly. Keep the vertex offset on the final output. */
internal fun ShaderGraph.withMaterialOutput(): ShaderGraph {
    if (target != ShaderTarget.SURFACE) return this
    val output = nodes.singleOrNull { it.type == SURFACE_OUTPUT } ?: return this
    val unlit = ShaderGraphNode(
        freeNodeId(UNLIT), UNLIT, output.x, output.y,
        values = output.values.filterKeys { it != VERTEX_OFFSET }.mapKeys { surfaceFieldKey(it.key) },
        options = mapOf("color_space" to "srgb"),
    )
    val sink = output.copy(
        type = MATERIAL_OUTPUT, x = output.x + 280f, values = output.values.filterKeys { it == VERTEX_OFFSET },
    )
    return copy(
        nodes = nodes.map { if (it.id == output.id) sink else it } + unlit,
        links = links.map { link ->
            if (link.to == output.id && link.input != VERTEX_OFFSET) {
                link.copy(to = unlit.id, input = surfaceFieldKey(link.input))
            } else link
        } + ShaderGraphLink(unlit.id, "BSDF", sink.id, "Surface"),
        groups = groups.map { if (output.id in it.nodes) it.copy(nodes = it.nodes + unlit.id) else it },
    )
}
