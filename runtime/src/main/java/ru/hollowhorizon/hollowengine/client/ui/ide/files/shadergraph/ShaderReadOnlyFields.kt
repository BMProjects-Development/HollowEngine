package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeShaderGraphDocument
import ru.hollowhorizon.hollowengine.client.ui.inspector.*

internal fun displayValue(values: List<Float>, width: Int): String =
    (0 until width).joinToString(", ") { formatValue(values.getOrElse(it) { values.lastOrNull() ?: 0f }) }

internal fun ShaderGraphNode.displayOption(option: ShaderOptionSpec): String {
    val value = options[option.name] ?: option.default
    return when (option.kind) {
        ShaderOptionKind.CHOICE -> optionValueTitle(option, value)
        ShaderOptionKind.TOGGLE -> graphText(if (value == "true") "render.yes" else "render.no")
        else -> value
    }
}

@Composable
internal fun ReadOnlyNode(
    document: HollowIdeShaderGraphDocument, node: ShaderGraphNode, kind: ShaderNodeType, types: ShaderGraphTypes?,
) {
    val graph = document.graph
    val inherited = graph.inheritedPins(node, kind, types)
    if (node.type == ShaderNodeLibrary.FUNCTION_CALL && types != null) {
        InspectorButton(graphText("call.open"), InspectorIcons.OPEN, "gn-open-call-${node.id}") {
            openShaderCall(document, node, types)
        }
    }
    if (kind.options.isNotEmpty()) Section(graphText("options")) {
        for (option in kind.options) Readonly(optionTitle(option), node.displayOption(option))
    }
    val inputs = kind.inputs(node)
    if (inputs.isNotEmpty()) Section(graphText("inputs")) {
        for (pin in inputs) {
            val edge = graph.linkInto(node.id, pin.name)
            val source = edge?.let { graph.node(it.from) }
            val type = types?.input(node.id, pin.name) ?: pin.type.fixed
            val value = when {
                edge != null && source != null -> source.title() + " · " + source.pinLabel(edge.output, true)
                pin.name in inherited && pin.name !in node.values -> graphText("socket.inherited")
                pin.fallback != null -> pin.fallback.name.lowercase()
                type == null || !type.isVector -> type?.title().orEmpty()
                else -> displayValue(node.values[pin.name] ?: pin.default, type.width)
            }
            Readonly(node.pinLabel(pin.name, false), value)
        }
    }
    if (kind.outputs.isNotEmpty()) Section(graphText("outputs")) {
        for (pin in kind.outputs) {
            val type = types?.output(node.id, pin.name) ?: pin.type.fixed
            Readonly(node.pinLabel(pin.name, true), type?.title() ?: pin.type.name)
            if (type == ShaderType.BUNDLE) for (field in types?.bundle(node.id, pin.name).orEmpty()) {
                Readonly(field.label.ifBlank { field.name }, field.type.title())
            }
        }
    }
}

@Composable
internal fun ReadOnlyGraph(graph: ShaderGraph) {
    if (graph.target == ShaderTarget.SURFACE) ReadOnlyRenderSettings(graph.state)
    if (graph.properties.isNotEmpty()) Section(graphText("properties")) {
        for (property in graph.properties) {
            val value = if (property.type == ShaderType.TEXTURE) property.texture
            else displayValue(property.default, property.type.width)
            Readonly(property.label.ifBlank { property.name }, value.ifEmpty { property.type.title() })
        }
    }
}
