package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import androidx.compose.runtime.Composable
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraph
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderPinSpec
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.graph.GraphEditorController
import ru.hollowhorizon.hollowengine.client.ui.graph.GraphNodeOpen
import ru.hollowhorizon.hollowengine.client.ui.graph.GraphNodeFrame
import ru.hollowhorizon.hollowengine.client.ui.graph.GraphNodeHeader
import ru.hollowhorizon.hollowengine.client.ui.graph.GraphPinView
import ru.hollowhorizon.hollowengine.client.ui.widgets.tooltipOnHover
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

internal const val ShaderGraphCanvasId = "shader-graph-canvas"

/** What the fields of a node do, and its arrow. */
internal interface ShaderNodeActions : ShaderFieldActions {
    fun toggleCollapsed(node: String)
    fun overrideInput(node: String, pin: ShaderPinSpec, enabled: Boolean)
}

/**
 * One node on the canvas, laid out as [box] says: the title, a row per output, option and input, the
 * preview, and the pins on its edges.
 */
@Composable
internal fun ShaderNodeView(
    graph: ShaderGraph,
    box: ShaderNodeBox,
    model: ShaderGraphEditorModel,
    controller: GraphEditorController,
    problem: String?,
    previews: ShaderGraphPreviews,
    actions: ShaderNodeActions,
) {
    val node = box.node
    val kind = box.kind
    GraphNodeFrame(
        controller, node.id, box.rect,
        listOfNotNull(
            "gn-node",
            "gn-${kind.category.name.lowercase()}",
            "collapsed".takeIf { node.collapsed },
            "error".takeIf { problem != null },
        ),
    ) {
        val open = if (node.type == ShaderNodeLibrary.FUNCTION_CALL && node.options["path"]?.isNotEmpty() == true) {
            GraphNodeOpen(node.options.getValue("path")) { model.openNode(node.id) }
        } else null
        GraphNodeHeader(node.id, node.title(), kind.displayIcon(), box.width, node.collapsed, problem, open = open) {
            actions.toggleCollapsed(node.id)
        }
        box.rows.forEach { row -> NodeRow(graph, box, row, model, controller, actions) }
        if (box.preview > 0f) {
            Box(
                tags = listOf("gn-node-preview"),
                modifier = Modifier.position(ShaderNodeLayout.INSET.px, box.previewTop.px)
                    .size(box.preview.px, box.previewHeight.px)
                    .drawBehind(key = node.id) {
                        drawTexture(bounds, { previews.texture(node.id) }, flipY = true, radius = PreviewRadius)
                    },
            )
        }
        if (!node.collapsed) box.pins.forEach { pin ->
            val connected = graph.links.any {
                if (pin.output) it.from == pin.node && it.output == pin.name else it.to == pin.node && it.input == pin.name
            }
            GraphPinView(controller, pin, node.x, node.y, connected,
                listOfNotNull(model.typeOf(pin)?.tag(), "gn-extend-pin".takeIf { pin.name == ExtendPin }),
                tooltip = model.pinTooltip(pin),
                onContextMenu = { x, y -> !pin.output && model.inputMenu(node, pin.name, x, y, actions) },
            )
        }
    }
}

@Composable
private fun NodeRow(
    graph: ShaderGraph,
    box: ShaderNodeBox,
    row: ShaderNodeRow,
    model: ShaderGraphEditorModel,
    controller: GraphEditorController,
    actions: ShaderNodeActions,
) {
    val node = box.node
    val input = when (row) {
        is ShaderNodeRow.Input -> row.pin
        is ShaderNodeRow.Value -> row.pin
        else -> null
    }
    Row(
        id = input?.let { "gn-row-${node.id}-${it.name}" },
        tags = listOf("gn-node-row"),
        modifier = Modifier.position(0.px, row.top.px).size(box.width.px, row.height.px)
            .padding(ShaderNodeLayout.INSET.px, 0.px)
            .alignItems(vertical = UiAlign.CENTER)
            .let { base ->
                if (input == null || !model.editable) base else base.capturePointerButtons(GLFW.GLFW_MOUSE_BUTTON_RIGHT).onPress { event ->
                    if (event.button != GLFW.GLFW_MOUSE_BUTTON_RIGHT) return@onPress
                    if (!model.inputMenu(node, input.name, event.x, event.y, actions)) {
                        controller.nodeMenu(node.id, event.x, event.y)
                    }
                    event.consume()
                }
            },
    ) {
        when (row) {
            is ShaderNodeRow.Output -> {
                Box(modifier = Modifier.size(0.px, 1.px).grow(1f))
                Text(node.pinLabel(row.name, true), tags = listOf("gn-pin-label", "output"))
            }

            is ShaderNodeRow.Input -> {
                Text(node.pinLabel(row.pin.name, false), tags = listOf("gn-pin-label"),
                    modifier = Modifier.size(0.px, UiLength.Fit).grow(1f))
                if (row.inherited) {
                    Text(
                        Lang.Hollowengine.Gui.Shadergraph.Socket.INHERITED.lang, id = "gn-inherit-${node.id}-${row.pin.name}",
                        tags = if (model.editable) listOf("gn-inherited", "editable") else listOf("gn-inherited"),
                        modifier = if (!model.editable) Modifier else Modifier.input(hoverable = true, clickable = true)
                            .tooltipOnHover(Lang.Hollowengine.Gui.Shadergraph.Socket.OVERRIDE.lang).onPress { event ->
                                if (event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) actions.overrideInput(node.id, row.pin, true)
                                event.consume()
                            },
                    )
                }
                val reads = row.pin.fallback?.takeIf { graph.linkInto(node.id, row.pin.name) == null }
                if (reads != null) Text(reads.name.lowercase(), tags = listOf("gn-pin-hint"))
            }

            is ShaderNodeRow.Value -> {
                val values =
                    node.values[row.pin.name]?.takeIf { it.isNotEmpty() } ?: row.pin.default.ifEmpty { listOf(0f) }
                if (model.editable) {
                    ValueFields(node, row.pin, values, row.components, actions)
                    if (row.reset) Box(
                        id = "gn-reset-${node.id}-${row.pin.name}", tags = listOf("gn-node-toggle"),
                        modifier = Modifier.input(hoverable = true, clickable = true)
                            .tooltipOnHover(Lang.Hollowengine.Gui.Shadergraph.Socket.RESET.lang).onPress { event ->
                                if (event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) actions.overrideInput(node.id, row.pin, false)
                                event.consume()
                            },
                    ) {
                        Image(Assets.Hollowengine.Textures.Gui.Icons.UNDO_ID, tags = listOf("gn-reset-icon"))
                    }
                } else StaticField(node.pinLabel(row.pin.name, false), displayValue(values, row.components))
            }

            is ShaderNodeRow.Extend -> {
                if (row.side == SocketSide.OUTPUT) Box(modifier = Modifier.size(0.px, 1.px).grow(1f))
                Text(
                    Lang.Hollowengine.Gui.Shadergraph.Socket.ADD.lang, id = "gn-extend-${node.id}", tags = listOf("gn-add-socket"),
                    modifier = if (!model.editable) Modifier else Modifier.input(hoverable = true, clickable = true)
                        .onPress { event ->
                            if (event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                                actions.openMenu(event.x, event.y, model.fieldItems(node))
                            }
                            event.consume()
                        },
                )
            }

            is ShaderNodeRow.Option -> box.kind.option(row.name)?.let { option ->
                if (model.editable) OptionField(graph, node, option, actions)
                else StaticField(optionTitle(option), node.displayOption(option))
            }
        }
    }
}

@Composable
private fun StaticField(label: String, value: String) {
    Text(label, tags = listOf("gn-pin-label"), modifier = Modifier.size(0.px, UiLength.Fit).grow(1f))
    Text(value, tags = listOf("gn-static-value"), modifier = Modifier.tooltipOnHover(value))
}

/** The corners of a preview, the same as of the fields on a node; a frame of a post effect fills it to them. */
private const val PreviewRadius = 5f
