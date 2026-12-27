package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeShaderGraphDocument
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.NumberField
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdown
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem

private const val UpIcon = "hollowengine:textures/gui/icons/up.svg"
private const val DownIcon = "hollowengine:textures/gui/icons/down.svg"
private const val MoreIcon = "hollowengine:textures/gui/icons/timeline/more.svg"
private const val SyncIcon = "hollowengine:textures/gui/icons/reload.svg"

@Composable
internal fun SocketInspector(document: HollowIdeShaderGraphDocument, node: ShaderGraphNode, types: ShaderGraphTypes?) {
    if (node.type == ShaderNodeLibrary.FUNCTION_CALL) {
        FunctionPicker(document, node, types)
        return
    }
    if (node.extendSide == null) return
    val pins = node.socketList()
    val separate = node.type == ShaderNodeLibrary.SEPARATE_BUNDLE
    val join = node.type == ShaderNodeLibrary.JOIN_BUNDLE
    val available = types?.let { document.graph.separateFields(node, it) }.orEmpty()
    val offered = available.filter { field -> pins.none { it.name == field.name } }
    fun update(next: List<ShaderSocket>) = document.edit { it.replaceSockets(node.copy(fields = next)) }

    Section(graphText(if (node.type == ShaderNodeLibrary.MATERIAL_OUTPUT) "socket.exports" else "socket.fields")) {
        if (join) {
            Hint(graphText("socket.priority"))
            if (types != null) {
                val owners = linkedMapOf<String, String>()
                val overrides = linkedMapOf<String, String>()
                for (socket in pins) {
                    val edge = document.graph.linkInto(node.id, socket.name) ?: continue
                    for (field in types.bundle(edge.from, edge.output)) {
                        val first = owners.putIfAbsent(field.name, socket.name)
                        if (first != null) overrides[field.name] = first
                    }
                }
                overrides.forEach { (field, input) -> Readonly(field, input) }
            }
        }
        pins.forEachIndexed { index, socket ->
            val id = "gn-socket-${node.id}-$index"
            var expanded by remember(id) { mutableStateOf(false) }
            fun replace(next: ShaderSocket) = document.edit { it.replaceSocket(node, index, next) }
            fun move(offset: Int) = update(pins.toMutableList().apply { add(index + offset, removeAt(index)) })

            Row(tags = listOf("insp-input-row")) {
                Row(modifier = Modifier.size(0.px).grow(1f)) {
                    NameRow("", socket.name, "$id-key") { replace(socket.copy(name = it)) }
                }
                if (!join) SocketPicker("$id-type", socket.type.title(), "socket-type") {
                    node.socketTypes.map { type ->
                        UiDropdownItem(type.title()) {
                            if (type != socket.type) replace(ShaderSocket(socket.name, type, label = socket.label))
                        }
                    }
                }
                InspectorIconButton(MoreIcon, graphText("socket.edit"), "$id-edit", active = expanded) { expanded = !expanded }
                if (pins.size > 1 || !join) {
                    InspectorIconButton(InspectorIcons.REMOVE, graphText("socket.remove"), "$id-remove",
                        tags = listOf("insp-inline-icon", "danger")) { update(pins.filterIndexed { i, _ -> i != index }) }
                }
            }

            if (expanded || join) {
                Row(tags = listOf("insp-input-row")) {
                    if (index > 0) InspectorIconButton(UpIcon, graphText("socket.up"), "$id-up") { move(-1) }
                    if (index < pins.lastIndex) InspectorIconButton(DownIcon, graphText("socket.down"), "$id-down") { move(1) }
                    if (expanded) Row(modifier = Modifier.size(0.px).grow(1f)) {
                        TextRow("", socket.label, "$id-label") { replace(socket.copy(label = it)) }
                    } else Readonly(graphText("socket.order"), (index + 1).toString())
                }
                if (expanded) {
                    Hint(graphText("socket.label_hint"))
                    if (separate || node.type == ShaderNodeLibrary.FUNCTION_INPUT && socket.type == ShaderType.BUNDLE) {
                        ToggleRow(graphText("socket.optional"), socket.optional) { replace(socket.copy(optional = it)) }
                    }
                    if ((separate && socket.optional || node.type == ShaderNodeLibrary.FUNCTION_INPUT) && socket.type.isVector) {
                        if (socket.type == ShaderType.COLOR) {
                            GraphColorField("$id-color", graphText("socket.default"), socket.default, 4) { replace(socket.copy(default = it)) }
                        } else Row(tags = listOf("insp-input-row")) {
                            Label(graphText("socket.default"))
                            val values = List(socket.type.width) { i -> socket.default.getOrElse(i) { socket.default.lastOrNull() ?: 0f } }
                            values.forEachIndexed { i, current ->
                                NumberField(current.toDouble(), id = "$id-default-$i", modifier = Modifier.size(0.px).grow(1f)) {
                                    replace(socket.copy(default = values.toMutableList().apply { set(i, it.toFloat()) }))
                                }
                            }
                        }
                    }
                }
            }
        }
        SocketPicker("gn-add-${node.id}", graphText("socket.add"), "socket-add") {
            val fields = offered.map { field ->
                UiDropdownItem(field.label.ifBlank { field.name }) { update(pins + field) }
            }
            fields + node.socketTypes.mapIndexed { index, type ->
                UiDropdownItem(type.title(), separatorBefore = fields.isNotEmpty() && index == 0) {
                    document.edit { it.replaceSockets(node.newSocket(if (join) "Bundle" else "Field", type)) }
                }
            }
        }
        if (available.isNotEmpty() && available.map { it.name to it.type } != pins.map { it.name to it.type }) {
            val lost = pins.filter { pin -> available.none { it.name == pin.name } }
            if (lost.isNotEmpty()) Hint(graphText("socket.sync_remove").format(lost.joinToString { it.name }))
            InspectorButton(graphText("socket.sync"), SyncIcon, "gn-sync-${node.id}") {
                update(available.map { field -> pins.find { it.name == field.name && it.type == field.type } ?: field })
            }
        }
    }
}

@Composable
private fun SocketPicker(id: String, text: String, tag: String, choices: () -> List<UiDropdownItem>) {
    var open by remember(id) { mutableStateOf(false) }
    UiDropdown(id, text, open, { open = it }, if (open) choices() else emptyList(), tags = listOf("socket-picker", tag))
}

@Composable
private fun FunctionPicker(document: HollowIdeShaderGraphDocument, node: ShaderGraphNode, types: ShaderGraphTypes?) {
    val path = node.options["path"].orEmpty()
    val owner = ShaderMaterials.locationOf(document.path)
    fun accepts(value: String) = value != owner && when (ShaderTarget.fromPath(value)) {
        ShaderTarget.SURFACE -> document.target != ShaderTarget.POST
        ShaderTarget.FUNCTION -> true
        else -> false
    }
    val called = path.takeIf(::accepts)?.let(ShaderMaterials::read)
    val updated = called?.let { node.withCallee(path, it) }
    Section(graphText("call.select")) {
        key(ShaderMaterials.version) {
            AssetPathField(
                path, graphText("call.select"), "gn-function-${node.id}",
                candidates = { ShaderMaterials.graphs.keys.filter(::accepts).sorted() },
                exists = { accepts(it) && ShaderMaterials.read(it) != null },
                placeholder = graphText("call.select"),
            ) { selected ->
                document.edit { graph ->
                    val asset = selected.takeIf(::accepts)?.let(ShaderMaterials::read)
                    val next = if (asset == null) node.copy(options = node.options + ("path" to selected))
                    else node.withCallee(selected, asset)
                    graph.replaceSockets(next)
                }
            }
        }
        if (updated != null) {
            if (types != null) InspectorButton(graphText("call.open"), InspectorIcons.OPEN, "gn-open-call-${node.id}") {
                openShaderCall(document, node, types)
            }
            if (updated != node) {
                val removed = (node.fields.map { it.name } - updated.fields.map { it.name }.toSet()) +
                    (node.results.map { it.name } - updated.results.map { it.name }.toSet())
                if (removed.isNotEmpty()) Hint(graphText("socket.sync_remove").format(removed.joinToString()))
                InspectorButton(graphText("socket.sync"), SyncIcon, "gn-update-call-${node.id}") {
                    document.edit { it.replaceSockets(updated) }
                }
            }
        } else if (path.isNotBlank()) Hint(graphText("call.missing"))
    }
}
