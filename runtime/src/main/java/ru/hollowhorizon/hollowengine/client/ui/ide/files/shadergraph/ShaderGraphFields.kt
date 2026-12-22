package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.toUi
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.common.scripting.ide.SlangScriptingAnalyzer
import ru.hollowhorizon.hollowengine.common.scripting.ide.SlangCompletions

/** What the fields of a node change, and the menus they open; the editor answers them. */
internal interface ShaderFieldActions {
    fun setValue(node: String, pin: String, values: List<Float>)
    fun setOption(node: String, option: String, value: String)
    fun openMenu(screenX: Float, screenY: Float, items: List<UiDropdownItem>)
    fun beginGesture()
    fun endGesture()
}

/** One choice of a node, edited in place: a menu of values, a box to tick, or text. */
@Composable
internal fun OptionField(
    graph: ShaderGraph,
    node: ShaderGraphNode,
    option: ShaderOptionSpec,
    actions: ShaderFieldActions,
) {
    if (node.type == ShaderNodeLibrary.SLANG_FILE) {
        SlangFileField(node, option, actions)
        return
    }
    val current = node.options[option.name] ?: option.default
    val id = "gn-option-${node.id}-${option.name}"
    when (option.kind) {
        ShaderOptionKind.TOGGLE -> Row(
            tags = listOf("gn-toggle"),
            modifier = Modifier.size(0.px, UiLength.Auto).grow(1f).alignItems(vertical = UiAlign.CENTER)
                .input(hoverable = true, clickable = true).onClick { event ->
                    if (event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) actions.setOption(
                        node.id,
                        option.name,
                        (current != "true").toString()
                    )
                    event.consume()
                },
        ) {
            Checkbox(
                checked = current == "true",
                id = "$id-box",
                tags = listOf("gn-checkbox"),
                onCheckedChange = { checked -> actions.setOption(node.id, option.name, checked.toString()) },
            )
            Text(optionTitle(option), tags = listOf("gn-pin-label"))
        }

        ShaderOptionKind.CHOICE -> {
            Text(
                optionTitle(option),
                tags = listOf("gn-pin-label"),
                modifier = Modifier.size(0.px, UiLength.Auto).grow(1f)
            )
            Chip(id, optionValueTitle(option, current)) { x, y ->
                actions.openMenu(x, y, choiceItems(option, current) { actions.setOption(node.id, option.name, it) })
            }
        }

        ShaderOptionKind.PROPERTY -> {
            val names = graph.properties.map { it.name }
            Chip(id, current.ifEmpty { graphText("pick_property") }) { x, y ->
                val items = if (names.isEmpty()) {
                    listOf(UiDropdownItem(graphText("no_properties"), enabled = false))
                } else {
                    names.map { name ->
                        UiDropdownItem(name, mark = UiMenuParts.radio(name == current)) {
                            actions.setOption(node.id, option.name, name)
                        }
                    }
                }
                actions.openMenu(x, y, items)
            }
        }

        ShaderOptionKind.TEXT -> {
            Text(
                optionTitle(option),
                tags = listOf("gn-pin-label"),
                modifier = Modifier.size(0.px, UiLength.Auto).grow(1f)
            )
            TextField(
                value = current,
                id = id,
                fontSize = 9f,
                tags = listOf("gn-field"),
                modifier = Modifier.size(FieldsWidth.px, FieldHeight.px),
                onChange = { actions.setOption(node.id, option.name, it) },
            )
        }

        ShaderOptionKind.SLANG -> SlangField(node, current, id) { actions.setOption(node.id, option.name, it) }

        ShaderOptionKind.EXPRESSION -> TextField(
            value = current,
            id = id,
            fontSize = 9f,
            insight = UiCodeInsight(
                highlighter = ShaderExpressionEditing.highlighter,
                completions = ShaderExpressionEditing.completions,
                diagnostics = ShaderExpressionEditing.diagnostics(current),
            ),
            tags = listOf("gn-field", "gn-expression"),
            modifier = Modifier.size(0.px, ExpressionHeight.px).grow(1f),
            onChange = { actions.setOption(node.id, option.name, it) },
        )
    }
}

/** What a choice is set to, which opens its menu where it was pressed. */
@Composable
internal fun Chip(
    id: String, text: String, width: Float = FieldsWidth, tag: String? = null, onOpen: (Float, Float) -> Unit,
) {
    Text(
        text,
        id = id,
        tags = listOfNotNull("gn-chip", tag),
        modifier = Modifier.size(width.px, UiLength.Auto).input(hoverable = true, clickable = true)
            .onPress { event ->
                if (event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) onOpen(event.x, event.y)
                event.consume()
            },
    )
}

/** How wide the fields of a row are together; the name takes what is left. */
internal const val FieldsWidth = 112f
internal const val FieldHeight = 20f

@Composable
internal fun PinMode(node: ShaderGraphNode, pin: ShaderPinSpec, actions: ShaderNodeActions) {
    val active = node.pinExpression(pin.name) != null
    Chip("gn-mode-${node.id}-${pin.name}", if (active) "123" else "fx", ModeWidth, "gn-pin-mode") { _, _ ->
        actions.editGraph { it.withPinExpression(node.id, pin.name, if (active) null else node.initialExpression(pin)) }
    }
}

internal const val ModeWidth = 28f

@Composable
internal fun PinExpressionType(node: ShaderGraphNode, pin: String, actions: ShaderNodeActions) {
    val key = "exprType.$pin"
    val current = node.options[key] ?: "auto"
    Chip("gn-expr-type-${node.id}-$pin", "$current ▾", 56f) { x, y ->
        val types = listOf("auto") + ShaderType.entries.filter { it.isVector }.map { it.slang }
        actions.openMenu(x, y, types.map { type ->
            UiDropdownItem(if (type == "auto") graphText("option.type.auto") else type,
                mark = UiMenuParts.radio(type == current)) { actions.setOption(node.id, key, type) }
        })
    }
}

@Composable
internal fun PinExpressionField(graph: ShaderGraph, node: ShaderGraphNode, pin: String, actions: ShaderNodeActions) {
    val parameters = graph.expressionPins()
    TextField(
        value = node.pinExpression(pin).orEmpty(), id = "gn-expr-${node.id}-$pin",
        insight = remember(parameters) { slangInsight(parameters) },
        fontSize = 10f, tags = listOf("gn-field", "gn-expression"),
        modifier = Modifier.size(0.px, FieldHeight.px).grow(1f),
        onChange = { source -> actions.editGraph { it.withPinExpression(node.id, pin, source) } },
    )
}
private const val ExpressionHeight = FieldHeight

internal fun slangInsight(arguments: List<SlangPin>): UiCodeInsight {
    val pins = arguments.associate { it.name to it.type.slang }
    val revision = pins.hashCode().toLong()
    return UiCodeInsight(
        highlighter = UiSyntaxHighlighter { text ->
            SlangScriptingAnalyzer.styledTokens(text, pins.keys).mapNotNull { (token, style) ->
                if (token.text.isBlank()) null else UiTextHighlight(token.start, token.end, style.toUi())
            }.toList()
        },
        completions = object : UiCompletionContributor {
            override val closeOnDelimiter = true
            override fun explicitItems(context: UiCompletionContext) = complete(context)
            override fun complete(context: UiCompletionContext): List<UiTextCompletion> {
                if (context.intentions) return emptyList()
                return SlangCompletions.items(context.text, context.caret, pins).map { it.toUi() }
            }
        },
        highlightRevision = revision,
        completionRevision = revision,
    )
}

@Composable
internal fun SlangField(node: ShaderGraphNode, value: String, id: String, changed: (String) -> Unit) {
    val arguments = node.inlineSignature()?.arguments.orEmpty()
    TextField(
        value = value, id = id, mode = UiTextFieldMode.MULTI_LINE,
        insight = remember(arguments) { slangInsight(arguments) },
        fontSize = 11f, wrap = true, tags = listOf("gn-field", "gn-slang-code"),
        modifier = Modifier.size(0.px, (ShaderNodeLayout.CODE_ROW - 4f).px).grow(1f),
        onChange = changed,
    )
}
