package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.UiColor
import ru.hollowhorizon.hollowengine.client.ui.graph.GraphNodeMetrics
import ru.hollowhorizon.hollowengine.client.ui.graph.GraphPin
import ru.hollowhorizon.hollowengine.client.ui.graph.GraphRect

/** What a row of a node shows. */
internal sealed interface ShaderNodeRow {
    val top: Float
    val height: Float

    data class Output(val name: String, override val top: Float) : ShaderNodeRow {
        override val height get() = ShaderNodeLayout.ROW
    }

    data class Ports(val output: Boolean, override val top: Float) : ShaderNodeRow {
        override val height get() = ShaderNodeLayout.ROW
    }

    data class AddPort(val output: Boolean, override val top: Float) : ShaderNodeRow {
        override val height get() = ShaderNodeLayout.FIELD_ROW
    }

    data class CodeHeader(override val top: Float) : ShaderNodeRow {
        override val height get() = ShaderNodeLayout.ROW
    }

    data class Expression(val name: String, override val top: Float) : ShaderNodeRow {
        override val height get() = ShaderNodeLayout.FIELD_ROW
    }

    data class Port(val pin: SlangPin, val output: Boolean, val primary: Boolean, override val top: Float) : ShaderNodeRow {
        override val height get() = ShaderNodeLayout.FIELD_ROW
    }

    data class Option(
        val name: String,
        val kind: ShaderOptionKind,
        override val top: Float,
        override val height: Float,
    ) : ShaderNodeRow

    /** An input that takes a link, or what it falls back to, or a texture: its name, and no field. */
    data class Input(val pin: ShaderPinSpec, override val top: Float) : ShaderNodeRow {
        override val height get() = ShaderNodeLayout.ROW
    }

    /** An input with nothing linked to it: its name and a field per component of its value. */
    data class Value(val pin: ShaderPinSpec, val components: Int, override val top: Float) : ShaderNodeRow {
        override val height get() = ShaderNodeLayout.FIELD_ROW
    }
}

/** Where everything of one node sits, in graph units from the corner of the node. */
internal class ShaderNodeBox(
    val node: ShaderGraphNode,
    val kind: ShaderNodeType,
    val width: Float,
    val height: Float,
    val rows: List<ShaderNodeRow>,
    val preview: Float,
    val previewHeight: Float,
    val previewTop: Float,
) {
    val rect: GraphRect get() = GraphRect(node.x, node.y, width, height)

    val isReroute: Boolean get() = kind.id == ShaderNodeLibrary.REROUTE

    val pins: List<GraphPin>
        get() = when {
            isReroute -> reroutePins()
            node.collapsed -> collapsedPins()
            else -> rowPins()
        }

    /** A reroute is a dot, and a link goes in and comes out of its middle. */
    private fun reroutePins(): List<GraphPin> {
        val x = node.x + width / 2f
        val y = node.y + height / 2f
        return listOf(
            GraphPin(node.id, ShaderNodeLibrary.REROUTE_INPUT, false, x, y),
            GraphPin(node.id, ShaderNodeLibrary.REROUTE_OUTPUT, true, x, y),
        )
    }

    private fun rowPins(): List<GraphPin> = rows.mapNotNull { row ->
        val y = node.y + row.top + row.height / 2f
        when (row) {
            is ShaderNodeRow.Output -> GraphPin(node.id, row.name, true, node.x + width, y)
            is ShaderNodeRow.Input -> GraphPin(node.id, row.pin.name, false, node.x, y)
            is ShaderNodeRow.Value -> GraphPin(node.id, row.pin.name, false, node.x, y)
            is ShaderNodeRow.Port -> GraphPin(node.id, row.pin.name, row.output, if (row.output) node.x + width else node.x, y)
            is ShaderNodeRow.Ports, is ShaderNodeRow.AddPort, is ShaderNodeRow.CodeHeader,
            is ShaderNodeRow.Expression, is ShaderNodeRow.Option -> null
        }
    }

    /** A collapsed node has no rows, so what is linked to it reaches the middle of its title bar. */
    private fun collapsedPins(): List<GraphPin> {
        val y = node.y + ShaderNodeLayout.COLLAPSED / 2f
        return kind.outputs(node).map { GraphPin(node.id, it.name, true, node.x + width, y) } +
                kind.inputs(node).map { GraphPin(node.id, it.name, false, node.x, y) }
    }
}

internal object ShaderNodeLayout {
    const val WIDTH = GraphNodeMetrics.WIDTH
    const val COLLAPSED = GraphNodeMetrics.COLLAPSED
    const val HEADER = GraphNodeMetrics.HEADER
    const val ROW = GraphNodeMetrics.ROW
    const val FIELD_ROW = GraphNodeMetrics.FIELD_ROW
    const val CODE_ROW = 104f
    const val INSET = GraphNodeMetrics.INSET
    const val PADDING = GraphNodeMetrics.PADDING
    const val REROUTE = GraphNodeMetrics.REROUTE

    fun of(graph: ShaderGraph, node: ShaderGraphNode, kind: ShaderNodeType, types: ShaderGraphTypes): ShaderNodeBox {
        if (kind.id == ShaderNodeLibrary.REROUTE) return ShaderNodeBox(node, kind, REROUTE, REROUTE, emptyList(), 0f, 0f, 0f)
        if (node.collapsed) return ShaderNodeBox(node, kind, WIDTH, COLLAPSED, emptyList(), 0f, 0f, 0f)
        val rows = ArrayList<ShaderNodeRow>()
        var y = HEADER + PADDING
        val signature = node.slangSignature()
        val editable = kind.id == ShaderNodeLibrary.SLANG_INLINE
        fun ports(pins: List<SlangPin>, output: Boolean) {
            if (!editable && pins.isEmpty()) return
            rows += ShaderNodeRow.Ports(output, y)
            y += ROW
            for (pin in pins) {
                rows += ShaderNodeRow.Port(pin, output, output && pin == signature?.result, y)
                y += FIELD_ROW
                if (!output && pin.type.isVector && node.pinExpression(pin.name) != null && graph.linkInto(node.id, pin.name) == null) {
                    rows += ShaderNodeRow.Expression(pin.name, y)
                    y += FIELD_ROW
                }
            }
            if (editable) {
                rows += ShaderNodeRow.AddPort(output, y)
                y += FIELD_ROW
            }
        }
        if (signature != null && editable) {
            ports(signature.inputs, output = false)
            rows += ShaderNodeRow.CodeHeader(y)
            y += ROW
        } else if (signature == null) kind.outputs(node).forEach { output ->
            rows += ShaderNodeRow.Output(output.name, y)
            y += ROW
        }
        kind.options.forEach { option ->
            val height = if (option.kind == ShaderOptionKind.SLANG) CODE_ROW else FIELD_ROW
            rows += ShaderNodeRow.Option(option.name, option.kind, y, height)
            y += height
        }
        if (signature != null) {
            if (!editable) ports(signature.inputs, output = false)
            ports(signature.outputs, output = true)
        } else kind.inputs(node).forEach { pin ->
            val linked = graph.linkInto(node.id, pin.name) != null
            val row = if (linked || pin.fallback != null && node.pinExpression(pin.name) == null || pin.type.fixed == ShaderType.TEXTURE) {
                ShaderNodeRow.Input(pin, y)
            } else {
                ShaderNodeRow.Value(pin, components(node, pin, types), y)
            }
            rows += row
            y += row.height
        }
        y += PADDING
        val width = when {
            signature != null || kind.id == ShaderNodeLibrary.SLANG_FILE || kind.id == ShaderNodeLibrary.SLANG_INLINE -> WIDTH * 1.65f
            node.options.keys.any { it.startsWith("expr.") } -> WIDTH * 1.55f
            else -> WIDTH
        }
        val preview = if (kind.showsPreview(node)) width - INSET * 2 else 0f
        val previewHeight = if (graph.target == ShaderTarget.POST) preview * ShaderGraphPreview.SCREEN_ASPECT else preview
        val previewTop = y
        if (preview > 0f) y += previewHeight + PADDING
        return ShaderNodeBox(node, kind, width, y, rows, preview, previewHeight, previewTop)
    }

    private fun components(node: ShaderGraphNode, pin: ShaderPinSpec, types: ShaderGraphTypes): Int {
        pin.type.fixed?.let { return it.width }
        val stored = node.values[pin.name]?.size ?: pin.default.size
        val resolved = types.input(node.id, pin.name)?.width ?: 1
        return maxOf(stored, resolved).coerceIn(1, 4)
    }
}

/** The colors of the pins and of the links between them; the pin rules of `graph-nodes.hss` use the same. */
internal fun ShaderType.color(): UiColor = when (this) {
    ShaderType.FLOAT -> rgb(0xA5ABC0)
    ShaderType.VEC2 -> rgb(0x44BC74)
    ShaderType.VEC3 -> rgb(0xF0CF60)
    ShaderType.VEC4 -> rgb(0xC774AA)
    ShaderType.TEXTURE -> rgb(0xC9874A)
}

private fun rgb(value: Int) = UiColor.fromArgb(OPAQUE or value)

private const val OPAQUE = 0xFF shl 24

internal fun ShaderType.tag(): String = "gn-type-${name.lowercase()}"

/** The icon of the nodes of a category that have none of their own. */
internal fun ShaderNodeCategory.icon(): String = graphIcon(
    when (this) {
        ShaderNodeCategory.INPUT -> "object"
        ShaderNodeCategory.MATH -> "math"
        ShaderNodeCategory.VECTOR -> "coordinates"
        ShaderNodeCategory.NORMAL -> "material"
        ShaderNodeCategory.RAY -> "coordinates"
        ShaderNodeCategory.UV -> "coordinates"
        ShaderNodeCategory.TEXTURE -> "texture"
        ShaderNodeCategory.PROCEDURAL -> "noise"
        ShaderNodeCategory.OUTPUT -> "output"
    }
)

/** The icon of a kind in the title bar of its nodes and in the add menu. */
internal fun ShaderNodeType.displayIcon(): String = icon ?: category.icon()
