package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeShaderGraphDocument
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.NumberField
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdown
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

private const val UpIcon = Assets.Hollowengine.Textures.Gui.Icons.UP_ID
private const val DownIcon = Assets.Hollowengine.Textures.Gui.Icons.DOWN_ID
private const val MoreIcon = Assets.Hollowengine.Textures.Gui.Icons.Timeline.MORE_ID
private const val SyncIcon = Assets.Hollowengine.Textures.Gui.Icons.RELOAD_ID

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
            Hint(Lang.Hollowengine.Gui.Shadergraph.Socket.PRIORITY.lang)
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
                InspectorIconButton(MoreIcon, Lang.Hollowengine.Gui.Shadergraph.Socket.EDIT.lang, "$id-edit", active = expanded) { expanded = !expanded }
                if (pins.size > 1 || !join) {
                    InspectorIconButton(InspectorIcons.REMOVE, Lang.Hollowengine.Gui.Shadergraph.Socket.REMOVE.lang, "$id-remove",
                        tags = listOf("insp-inline-icon", "danger")) { update(pins.filterIndexed { i, _ -> i != index }) }
                }
            }

            if (expanded || join) {
                Row(tags = listOf("insp-input-row")) {
                    if (index > 0) InspectorIconButton(UpIcon, Lang.Hollowengine.Gui.Shadergraph.Socket.UP.lang, "$id-up") { move(-1) }
                    if (index < pins.lastIndex) InspectorIconButton(DownIcon, Lang.Hollowengine.Gui.Shadergraph.Socket.DOWN.lang, "$id-down") { move(1) }
                    if (expanded) Row(modifier = Modifier.size(0.px).grow(1f)) {
                        TextRow("", socket.label, "$id-label") { replace(socket.copy(label = it)) }
                    } else Readonly(Lang.Hollowengine.Gui.Shadergraph.Socket.ORDER.lang, (index + 1).toString())
                }
                if (expanded) {
                    Hint(Lang.Hollowengine.Gui.Shadergraph.Socket.LABEL_HINT.lang)
                    if (separate || node.type == ShaderNodeLibrary.FUNCTION_INPUT && socket.type == ShaderType.BUNDLE) {
                        ToggleRow(Lang.Hollowengine.Gui.Shadergraph.Socket.OPTIONAL.lang, socket.optional) { replace(socket.copy(optional = it)) }
                    }
                    if ((separate && socket.optional || node.type == ShaderNodeLibrary.FUNCTION_INPUT) && socket.type.isVector) {
                        if (socket.type == ShaderType.COLOR) {
                            GraphColorField("$id-color", Lang.Hollowengine.Gui.Shadergraph.Socket.DEFAULT.lang, socket.default, 4) { replace(socket.copy(default = it)) }
                        } else Row(tags = listOf("insp-input-row")) {
                            Label(Lang.Hollowengine.Gui.Shadergraph.Socket.DEFAULT.lang)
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
        SocketPicker("gn-add-${node.id}", Lang.Hollowengine.Gui.Shadergraph.Socket.ADD.lang, "socket-add") {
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
            if (lost.isNotEmpty()) Hint(Lang.Hollowengine.Gui.Shadergraph.Socket.SYNC_REMOVE.lang.format(lost.joinToString { it.name }))
            InspectorButton(Lang.Hollowengine.Gui.Shadergraph.Socket.SYNC.lang, SyncIcon, "gn-sync-${node.id}") {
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
    Section(Lang.Hollowengine.Gui.Shadergraph.Call.SELECT.lang) {
        key(ShaderMaterials.version) {
            AssetPathField(
                path, Lang.Hollowengine.Gui.Shadergraph.Call.SELECT.lang, "gn-function-${node.id}",
                candidates = { ShaderMaterials.graphs.keys.filter(::accepts).sorted() },
                exists = { accepts(it) && ShaderMaterials.read(it) != null },
                placeholder = Lang.Hollowengine.Gui.Shadergraph.Call.SELECT.lang,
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
            if (types != null) InspectorButton(Lang.Hollowengine.Gui.Shadergraph.Call.OPEN.lang, InspectorIcons.OPEN, "gn-open-call-${node.id}") {
                openShaderCall(document, node, types)
            }
            if (updated != node) {
                val removed = (node.fields.map { it.name } - updated.fields.map { it.name }.toSet()) +
                    (node.results.map { it.name } - updated.results.map { it.name }.toSet())
                if (removed.isNotEmpty()) Hint(Lang.Hollowengine.Gui.Shadergraph.Socket.SYNC_REMOVE.lang.format(removed.joinToString()))
                InspectorButton(Lang.Hollowengine.Gui.Shadergraph.Socket.SYNC.lang, SyncIcon, "gn-update-call-${node.id}") {
                    document.edit { it.replaceSockets(updated) }
                }
            }
        } else if (path.isNotBlank()) Hint(Lang.Hollowengine.Gui.Shadergraph.Call.MISSING.lang)
    }
}
