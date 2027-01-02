package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.graph.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeShaderGraphDocument
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

/** A material graph as [GraphEditorController] sees it, made anew for each graph drawn. */
internal class ShaderGraphEditorModel(
    private val document: HollowIdeShaderGraphDocument,
    private val code: ShaderGraphCode,
    val nodes: ShaderGraphScene,
    private val select: (GraphSelection) -> Unit,
) : GraphEditorModel {
    private val graph = document.graph
    private val owner = ShaderMaterials.locationOf(document.path)
    private val pinsByNode = nodes.pins.groupBy { it.node }

    override val scene: GraphEditorScene = GraphEditorScene(
        boxes = nodes.boxes.mapValues { it.value.rect },
        titles = nodes.boxes.mapValues { it.value.node.title() },
        reroutes = nodes.boxes.filterValues { it.isReroute }.keys,
        pins = nodes.pins,
        links = graph.links.mapNotNull { each ->
            val from = pinsByNode[each.from]?.firstOrNull { it.output && it.name == each.output }
                ?: return@mapNotNull null
            val to = pinsByNode[each.to]?.firstOrNull { !it.output && it.name == each.input }
                ?: return@mapNotNull null
            GraphLinkView(each, from, to, pinColor(from), style = linkStyle(from))
        },
        frames = nodes.frames.mapNotNull { (id, rect) ->
            graph.group(id)?.let { GraphFrameView(id, it.title.ifBlank { Lang.Hollowengine.Gui.Graph.Editor.GROUP.lang }, GraphGroupColors.of(it.color), rect) }
        },
        cards = nodes.cards.values.map { card ->
            GraphCardView(
                card.group.id, card.group.title.ifBlank { Lang.Hollowengine.Gui.Graph.Editor.GROUP.lang }, GraphGroupColors.of(card.group.color),
                card.rect, card.inputs, card.outputs,
            )
        },
    )

    override val editable: Boolean get() = !document.readOnly
    override val history: UndoHistory get() = document.history

    override fun beginGesture() = document.beginGesture()
    override fun endGesture() = document.endGesture()
    override fun cancelGesture() = document.cancelGesture()

    override fun positionOf(node: String) = document.graph.node(node)?.let { it.x to it.y }

    override fun moveNodes(positions: Map<String, Pair<Float, Float>>) = document.edit { it.withNodesAt(positions) }

    override fun pinColor(pin: GraphPin): Color = typeOf(pin)?.color() ?: GraphLinkColor

    override fun linkStyle(pin: GraphPin): GraphLinkStyle =
        if (typeOf(pin) == ShaderType.BUNDLE) GraphLinkStyle.RIBBON else GraphLinkStyle.WIRE

    override fun searchText(node: String): String {
        val current = graph.node(node) ?: return ""
        return buildString {
            appendLine(scene.titles[node])
            current.options.values.forEach { appendLine(it) }
            for (socket in current.fields + current.results) {
                appendLine(socket.name)
                appendLine(socket.label)
            }
        }
    }

    fun typeOf(pin: GraphPin): ShaderType? = if (pin.output) code.types.output(pin.node, pin.name) else code.types.input(pin.node, pin.name)

    fun inputMenu(node: ShaderGraphNode, input: String, x: Float, y: Float, actions: ShaderFieldActions): Boolean {
        if (!editable || node.collapsed) return false
        val pin = pinsByNode[node.id]?.firstOrNull { !it.output && it.name == input } ?: return false
        val property = graph.exposedProperty(node, input, code.types) ?: return false
        val title = if (graph.target == ShaderTarget.SURFACE) "property.publish" else "property.publish_post"
        val item = UiDropdownItem(graphText(title), mark = UiMenuParts.icon(Assets.Hollowengine.Textures.Gui.Icons.Graph.PROPERTY_ID)) {
            val current = document.graph
            if (current != graph) return@UiDropdownItem
            val occupied = scene.boxes.values + scene.cards.map { it.rect }
            val next = current.withExposedProperty(pin, property, code.types, occupied)
            if (current == next) return@UiDropdownItem
            document.edit { next }
            select(GraphSelection.of(next.nodes.last().id))
        }
        actions.openMenu(x, y, listOf(item))
        return true
    }

    override fun pinTooltip(pin: GraphPin): String? {
        if (pin.name == ExtendPin) return Lang.Hollowengine.Gui.Shadergraph.Socket.DRAG.lang
        val type = typeOf(pin) ?: return null
        val label = graph.node(pin.node)?.pinLabel(pin.name, pin.output) ?: pin.name
        val title = "$label: ${type.title()}"
        if (type != ShaderType.BUNDLE) return title
        val fields = if (pin.output) code.types.bundle(pin.node, pin.name)
        else graph.linkInto(pin.node, pin.name)?.let { code.types.bundle(it.from, it.output) }.orEmpty()
        return (listOf(title) + fields.map { "  ${it.name}: ${it.type.title()}" }).joinToString("\n")
    }

    override fun connect(from: GraphPin, to: GraphPin) {
        val output = if (from.output) from else to
        val input = if (from.output) to else from
        document.edit { it.connectPins(output.node, output.name, input.node, input.name, code.types) }
    }

    override fun connectToNode(pending: GraphPendingLink, node: String) {
        val box = nodes.boxes[node] ?: return
        if (pending.fromOutput) {
            val target = box.node.inputFor(carried(pending)) { graph.linkInto(node, it) == null } ?: return
            document.edit { it.connectPins(pending.node, pending.pin, node, target, code.types) }
        } else {
            val output = box.node.outputFor(intoType(pending) ?: return, code.types) ?: return
            document.edit { it.connectPins(node, output, pending.node, pending.pin, code.types) }
        }
    }

    override fun detach(input: GraphPin): GraphPin? {
        val existing = graph.linkInto(input.node, input.name) ?: return null
        document.edit { it.withoutLinkInto(input.node, input.name) }
        return scene.pins.firstOrNull { it.node == existing.from && it.output && it.name == existing.output }
    }

    private fun carried(pending: GraphPendingLink) = code.types.output(pending.node, pending.pin) ?: ShaderType.FLOAT

    private fun intoType(pending: GraphPendingLink): ShaderPinType? {
        val owner = graph.node(pending.node) ?: return null
        if (pending.pin == ExtendPin) return if (owner.type == ShaderNodeLibrary.JOIN_BUNDLE) ShaderPinType.BUNDLE else ShaderPinType.PASS
        return ShaderNodeTypes.of(owner)?.input(owner, pending.pin)?.type
    }

    /** A new node at ([x], [y]), with what [then] makes of the graph in the same step back. */
    private fun add(
        prototype: ShaderGraphNode,
        x: Float,
        y: Float,
        then: ShaderGraph.(ShaderGraphNode) -> ShaderGraph = { this },
    ) {
        val node = prototype.copy(id = document.graph.freeNodeId(prototype.type), x = x, y = y)
        document.edit { it.withNode(node).then(node) }
        select(GraphSelection.of(node.id))
    }

    /** The add menu, showing only what can take the link, and a reroute, which always can. */
    override fun offerNodes(pending: GraphPendingLink, x: Float, y: Float): List<UiDropdownItem> {
        val half = ShaderNodeLayout.REROUTE / 2f
        val reroute = ShaderNodeTypes.of(ShaderNodeLibrary.REROUTE)?.prototype ?: return emptyList()
        val items = if (pending.fromOutput) {
            val carried = carried(pending)
            val rerouteItem = graphRerouteItem {
                add(reroute, x - half, y - half) { node ->
                    connectPins(pending.node, pending.pin, node.id, ShaderNodeLibrary.REROUTE_INPUT, code.types)
                }
            }
            listOf(rerouteItem) + addNodeItems(graph, owner, { it.inputFor(carried) != null }) { kind ->
                add(kind, x, y - ShaderNodeLayout.HEADER) { node ->
                    node.inputFor(carried)?.let { pin -> connectPins(pending.node, pending.pin, node.id, pin, code.types) } ?: this
                }
            }
        } else {
            val into = intoType(pending) ?: return emptyList()
            val rerouteItem = graphRerouteItem {
                add(reroute, x - half, y - half) { node ->
                    connectPins(node.id, ShaderNodeLibrary.REROUTE_OUTPUT, pending.node, pending.pin, code.types)
                }
            }
            listOf(rerouteItem) + addNodeItems(graph, owner, { it.outputFor(into) != null }) { kind ->
                add(kind, x - ShaderNodeLayout.WIDTH, y - ShaderNodeLayout.HEADER) { node ->
                    node.outputFor(into)?.let { output -> connectPins(node.id, output, pending.node, pending.pin, code.types) } ?: this
                }
            }
        }
        return items.mapIndexed { index, item -> if (index == 1) item.copy(separatorBefore = true) else item }
    }

    override fun isLinked(node: String): Boolean = document.graph.links.any { it.from == node || it.to == node }

    /** Whatever fed the link feeds the node, and the node feeds where the link went. */
    override fun insertIntoLink(link: Any, node: String) {
        val target = link as ShaderGraphLink
        val current = document.graph
        if (target !in current.links) return
        val placed = current.node(node) ?: return
        val input = placed.inputFor(code.types.output(target.from, target.output) ?: ShaderType.FLOAT) ?: return
        val into = current.node(target.to)?.let { ShaderNodeTypes.of(it)?.input(it, target.input)?.type } ?: return
        val output = placed.outputFor(into) ?: return
        document.edit {
            it.withoutLink(target).connectPins(target.from, target.output, node, input, code.types)
                .connectPins(node, output, target.to, target.input, code.types)
        }
    }

    override fun removeLink(link: Any) = document.edit { it.withoutLink(link as ShaderGraphLink) }

    override fun addReroute(link: Any, x: Float, y: Float): GraphSelection {
        val id = graph.freeNodeId(ShaderNodeLibrary.REROUTE)
        val half = ShaderNodeLayout.REROUTE / 2f
        document.edit { it.withReroute(link as ShaderGraphLink, id, x - half, y - half) }
        return GraphSelection.of(id)
    }

    override fun removeNodes(nodes: Set<String>) = document.edit { it.withoutNodes(nodes) }

    override fun duplicate(nodes: Set<String>): Set<String> {
        val (next, copies) = document.graph.withDuplicates(nodes)
        document.edit { next }
        return copies.toSet()
    }

    override fun groupMembers(group: String): Set<String> =
        graph.group(group)?.nodes?.filter { graph.node(it) != null }?.toSet().orEmpty()

    override fun isGrouped(node: String): Boolean = graph.groupOf(node) != null

    override fun groupNodes(nodes: Set<String>): GraphSelection? {
        if (nodes.isEmpty()) return null
        val (next, id) = graph.withGroup(nodes, Lang.Hollowengine.Gui.Graph.Editor.GROUP.lang)
        if (id.isEmpty()) return null
        document.edit { next }
        return GraphSelection(nodes, group = id)
    }

    /** Takes apart the group of [selection], or every group its nodes are in; the nodes stay selected. */
    override fun ungroup(selection: GraphSelection): GraphSelection? {
        val groups = selection.group?.let(::listOf) ?: selection.nodes.mapNotNull { graph.groupOf(it)?.id }.distinct()
        if (groups.isEmpty()) return null
        document.edit { graph -> groups.fold(graph) { current, id -> current.withoutGroup(id) } }
        return GraphSelection(selection.nodes)
    }

    override fun setMembership(nodes: Set<String>, group: String?) = document.edit { it.withMembership(nodes, group) }

    override fun removeGroup(group: String) = document.edit { it.withoutGroup(group) }

    override fun toggleGroup(group: String) =
        document.edit { graph -> graph.withGroupChanged(group) { it.copy(collapsed = !it.collapsed) } }

    override fun isCollapsed(group: String): Boolean = graph.group(group)?.collapsed == true

    fun fieldItems(node: ShaderGraphNode): List<UiDropdownItem> = buildList {
        val available = graph.separateFields(node, code.types).filter { field -> node.fields.none { it.name == field.name } }
        for (field in available) {
            add(UiDropdownItem(field.label.ifBlank { field.name }, tail = UiMenuParts.shortcut(field.type.title())) {
                document.edit { it.replaceSockets(node.copy(fields = node.fields + field)) }
            })
        }
        node.socketTypes.forEachIndexed { index, type ->
            add(UiDropdownItem(type.title(), separatorBefore = index == 0 && available.isNotEmpty()) {
                document.edit { it.replaceSockets(node.newSocket(if (node.type == ShaderNodeLibrary.JOIN_BUNDLE) "Bundle" else "Field", type)) }
                select(GraphSelection.of(node.id))
            })
        }
    }

    override fun openNode(node: String): Boolean {
        val call = graph.node(node)?.takeIf { it.type == ShaderNodeLibrary.FUNCTION_CALL } ?: return false
        return openShaderCall(document, call, code.types)
    }

    fun addCall(path: String, x: Float, y: Float): Boolean {
        val target = ShaderMaterials.read(path) ?: return false
        if (!editable || path == owner || target.target == ShaderTarget.POST) return false
        if (target.target == ShaderTarget.SURFACE && graph.target == ShaderTarget.POST) return false
        add(ShaderNodeLibrary.call(path, target), x, y)
        return true
    }

    override fun nodeItems(node: String): List<UiDropdownItem> = buildList {
        val box = nodes.boxes[node] ?: return@buildList
        if (box.isReroute) return@buildList
        if (box.node.type == ShaderNodeLibrary.FUNCTION_CALL) {
            add(UiDropdownItem(Lang.Hollowengine.Gui.Shadergraph.Call.OPEN.lang) { openNode(node) })
        }
        if (!editable) return@buildList
        if (box.node.extendSide != null) {
            add(UiDropdownItem(Lang.Hollowengine.Gui.Shadergraph.Socket.ADD.lang, children = fieldItems(box.node)))
        }
        if (box.node.canPreview(box.kind)) {
            add(UiDropdownItem(Lang.Hollowengine.Gui.Shadergraph.SHOW_PREVIEW.lang, mark = UiMenuParts.check(box.kind.showsPreview(box.node))) {
                document.edit { it.withPreview(node, !box.kind.showsPreview(box.node)) }
            })
        }
        val selected = document.editorState { ShaderGraphEditorState() }.editor.selection.nodes
        if (selected.isNotEmpty() && document.path.isNotBlank()) {
            val extraction = graph.extractFunction(selected, code.types)
            add(UiDropdownItem(Lang.Hollowengine.Gui.Shadergraph.Call.EXTRACT.lang, enabled = extraction != null) {
                val call = extraction?.publish(document) ?: return@UiDropdownItem
                select(GraphSelection.of(call.id))
            })
        }
    }

    override fun isRemovable(node: String): Boolean =
        graph.node(node)?.let { it.type != ShaderNodeLibrary.FUNCTION_INPUT && ShaderNodeTypes.of(it)?.master == null } == true

    override fun addItems(x: Float, y: Float): List<UiDropdownItem> = addNodeItems(graph, owner) { add(it, x, y) }
}
