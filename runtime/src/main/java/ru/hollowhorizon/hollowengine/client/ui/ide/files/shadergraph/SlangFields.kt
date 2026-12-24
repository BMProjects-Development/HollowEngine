package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import androidx.compose.runtime.*
import net.minecraft.resources.ResourceLocation
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.graph.GraphEditorController
import ru.hollowhorizon.hollowengine.client.ui.graph.GraphMenu
import ru.hollowhorizon.hollowengine.client.ui.graph.GraphSelection
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDrag
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeShaderGraphDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.projectPathReference
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts

internal fun slangDropLocation(item: UiDragItem): String? {
    val file = item.payload as? HollowIdeFileDrag ?: return null
    if (file.isDirectory || !file.path.startsWith("assets/")) return null
    val ref = projectPathReference(file.path)
    if (!ref.endsWith(".slang") && ShaderMaterials.functions[ref]?.graph == null) return null
    if (':' !in ref || ".." in ref || ResourceLocation.tryParse(ref) == null) return null
    return ref
}

@Composable
internal fun Modifier.slangDrop(document: HollowIdeShaderGraphDocument, controller: GraphEditorController): Modifier {
    if (document.readOnly) return this
    return dropTarget(
        id = "slang-canvas",
        accepts = { slangDropLocation(it) != null },
        onDrop = { item, x, y -> dropSlang(document, controller, item, x, y) },
    )
}

internal fun dropSlang(
    document: HollowIdeShaderGraphDocument, controller: GraphEditorController, item: UiDragItem, x: Float, y: Float,
): Boolean {
    if (document.readOnly) return false
    val location = slangDropLocation(item) ?: return false
    val type = if (location.endsWith(FUNCTION_EXTENSION)) location else ShaderNodeLibrary.SLANG_FILE
    val id = document.graph.freeNodeId(type)
    val node = ShaderGraphNode(
        id, type, controller.view.toGraphX(x - controller.canvas.x),
        controller.view.toGraphY(y - controller.canvas.y),
        options = if (type == ShaderNodeLibrary.SLANG_FILE) mapOf("file" to location) else emptyMap(),
    )
    val source = if (type == ShaderNodeLibrary.SLANG_FILE) node.slangFile else null
    val selected = source?.functions?.firstOrNull()
    val placed = if (selected == null) node else node.copy(
        options = node.options + ("function" to source.selector(selected)),
    )
    document.edit { it.withNode(placed) }
    controller.select(GraphSelection.of(id))
    if (source != null && source.functions.size > 1) {
        controller.menu = GraphMenu(x, y, functionItems(placed, source) { value ->
            document.edit { it.withOption(id, "function", value) }
        }, search = true)
    }
    return true
}

private fun functionItems(node: ShaderGraphNode, file: SlangFile?, pick: (String) -> Unit): List<UiDropdownItem> {
    if (file == null || file.functions.isEmpty()) return listOf(UiDropdownItem(graphText("slang.no_functions"), enabled = false))
    val selected = file.select(node.options)
    return file.functions.map { fn ->
        UiDropdownItem(fn.header, mark = UiMenuParts.radio(fn == selected)) { pick(file.selector(fn)) }
    }
}

@Composable
internal fun SlangFileField(node: ShaderGraphNode, option: ShaderOptionSpec, actions: ShaderFieldActions) {
    val id = "gn-option-${node.id}-${option.name}"
    Text(optionTitle(option), tags = listOf("gn-pin-label"), modifier = Modifier.size(0.px, UiLength.Auto).grow(1f))
    if (option.kind == ShaderOptionKind.SLANG_FILE) {
        CommitField(id, node.slangLocation, Modifier.size(218.px, FieldHeight.px)) {
            actions.setOption(node.id, option.name, it)
        }
    } else {
        val file = node.slangFile
        val current = file?.select(node.options)?.name ?: node.options["function"] ?: graphText("slang.no_functions")
        Chip(id, current, 218f) { x, y ->
            actions.openMenu(x, y, functionItems(node, file) { actions.setOption(node.id, option.name, it) })
        }
    }
}

private fun types(output: Boolean, current: ShaderType?, pick: (ShaderType) -> Unit) =
    ShaderType.entries.filter { !output || it.isVector }.map { type ->
        val hint = when (type) {
            ShaderType.FLOAT -> graphText("node.input.float")
            ShaderType.TEXTURE -> graphText("node.input.main_texture")
            else -> graphText("slang.vector${type.width}")
        }
        UiDropdownItem(type.slang, mark = UiMenuParts.radio(type == current), tail = UiMenuParts.shortcut(hint)) {
            pick(type)
        }
    }

private fun ShaderInput.label() = graphText(if (this == ShaderInput.COLOR) "node.input.color" else "node.input.${name.lowercase()}")

private const val typeWidth = 78f
private const val removeWidth = 22f

@Composable
internal fun SlangHeading(title: String) {
    Text(title, tags = listOf("gn-pin-label"), modifier = Modifier.size(0.px, UiLength.Auto).grow(1f))
}

@Composable
private fun SlangDetail(text: String, width: Float = FieldsWidth) {
    Text(text, tags = listOf("gn-slang-detail"), modifier = Modifier.size(width.px, UiLength.Auto))
}

@Composable
internal fun SlangPortHeader(output: Boolean, editable: Boolean) {
    SlangHeading(graphText(if (output) "outputs" else "inputs"))
    SlangDetail(graphText("option.type"), typeWidth)
    SlangDetail(graphText(if (output) "slang.output_value" else "slang.input_value"))
    if (!output) Box(modifier = Modifier.size(ModeWidth.px, 1.px))
    if (editable) Box(modifier = Modifier.size(removeWidth.px, 1.px))
}

@Composable
internal fun SlangAddPort(target: ShaderTarget, node: ShaderGraphNode, output: Boolean, actions: ShaderNodeActions) {
    val title = graphText(if (output) "slang.add_output" else "slang.add_input")
    if (output) Box(modifier = Modifier.size(0.px, 1.px).grow(1f))
    Chip("gn-add-${node.id}-$output", "+  $title", 120f, "gn-slang-add") { x, y ->
        val items = types(output, null) { type ->
            actions.editGraph { it.addSlangPin(node.id, output, type) }
        }.toMutableList()
        if (!output) {
            val signature = node.inlineSignature() ?: return@Chip
            val taken = (signature.inputs + signature.outputs).map { it.name }
            val sources = target.inputs.filter { it.slangPreset != null }
            sources.forEachIndexed { index, source ->
                val name = requireNotNull(source.slangPreset)
                items += UiDropdownItem(
                    label = name, tail = UiMenuParts.shortcut(source.label()),
                    enabled = name !in taken, separatorBefore = index == 0,
                ) { actions.editGraph { it.addSlangPin(node.id, false, source.type, source) } }
            }
        }
        actions.openMenu(x, y, items)
    }
}

@Composable
internal fun SlangPortField(graph: ShaderGraph, node: ShaderGraphNode, row: ShaderNodeRow.Port, actions: ShaderNodeActions) {
    val pin = row.pin
    val id = "gn-port-${node.id}-${row.output}-${pin.name}"
    fun change(next: SlangPin?) = actions.editGraph { it.editSlangPin(node.id, row.output, pin.name, next) }
    val editable = node.type == ShaderNodeLibrary.SLANG_INLINE
    if (editable) {
        CommitField(id, pin.name, Modifier.size(0.px, FieldHeight.px).grow(1f)) { name ->
            if (slangIdentifier.matches(name)) change(pin.copy(name = name))
        }
        Chip("$id-type", pin.type.slang, typeWidth) { x, y ->
            actions.openMenu(x, y, types(row.output, pin.type) { change(pin.copy(type = it)) })
        }
    } else {
        SlangHeading(pin.name)
        SlangDetail(pin.type.slang, typeWidth)
    }
    val input = node.slangInput(pin)
    val fallback = input.fallback
    val canEdit = !row.output && pin.type.isVector && graph.linkInto(node.id, pin.name) == null
    when {
        row.primary -> SlangDetail(graphText("slang.return"))
        row.output && !editable -> SlangDetail(graphText(if (pin.direction == SlangDirection.INOUT) "slang.inout" else "slang.assign"))
        row.output -> SlangDetail(graphText("slang.assign"))
        graph.linkInto(node.id, pin.name) != null -> SlangDetail(graphText("slang.linked"))
        canEdit && node.pinExpression(pin.name) != null -> SlangDetail("Slang")
        fallback != null -> SlangDetail(fallback.label())
        else -> {
            val stored = node.values[pin.name].orEmpty()
            val values = List(pin.type.width) { stored.getOrNull(it) ?: stored.lastOrNull() ?: 0f }
            Row(tags = listOf("gn-fields"), modifier = Modifier.size(FieldsWidth.px, UiLength.Auto)) {
                values.forEachIndexed { index, value ->
                    GraphNumber("$id-$index", value, actions) { next ->
                        actions.setValue(node.id, pin.name, values.toMutableList().also { it[index] = next })
                    }
                }
            }
        }
    }
    if (canEdit) PinMode(node, input, actions)
    else if (!row.output) Box(modifier = Modifier.size(ModeWidth.px, 1.px))
    if (editable) {
        if (row.primary) Box(modifier = Modifier.size(removeWidth.px, 1.px))
        else Chip("$id-remove", "X", removeWidth, "gn-remove") { _, _ -> change(null) }
    }
}

/** Don't rewire a graph or look up a resource on each keystroke. */
@Composable
private fun CommitField(id: String, value: String, modifier: Modifier, commit: (String) -> Unit) {
    var draft by remember(id, value) { mutableStateOf(value) }
    fun finish() {
        val next = draft.trim()
        draft = value
        if (next.isNotBlank() && next != value) commit(next)
    }
    TextField(
        id = id, value = draft, fontSize = 9f, tags = listOf("gn-field"), onChange = { draft = it },
        modifier = modifier.onUnfocus { finish() }.onKeyInput { input ->
            when (input.key) {
                GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> finish()
                GLFW.GLFW_KEY_ESCAPE -> draft = value
                else -> return@onKeyInput
            }
            input.consume()
        },
    )
}
