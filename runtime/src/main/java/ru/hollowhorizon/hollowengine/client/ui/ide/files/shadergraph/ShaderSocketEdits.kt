package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.COMBINE_BUNDLE
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.FUNCTION_INPUT
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.FUNCTION_OUTPUT
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.JOIN_BUNDLE
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.MATERIAL_OUTPUT
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.PROPERTY
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.SEPARATE_BUNDLE

/** A temporary drop target. Real sockets always have a nonempty key. */
internal const val ExtendPin = ""

internal enum class SocketSide { INPUT, OUTPUT }

internal fun ShaderGraph.withOverride(id: String, pin: ShaderPinSpec, enabled: Boolean): ShaderGraph {
    if (enabled) return withValue(id, pin.name, pin.default.ifEmpty { listOf(0f) })
    return copy(nodes = nodes.map { if (it.id == id) it.copy(values = it.values - pin.name) else it })
}

internal val ShaderGraphNode.extendSide: SocketSide?
    get() = when (type) {
        COMBINE_BUNDLE, JOIN_BUNDLE, FUNCTION_OUTPUT, MATERIAL_OUTPUT -> SocketSide.INPUT
        SEPARATE_BUNDLE, FUNCTION_INPUT -> SocketSide.OUTPUT
        else -> null
    }

internal val ShaderGraphNode.socketTypes: List<ShaderType>
    get() = when (type) {
        JOIN_BUNDLE -> listOf(ShaderType.BUNDLE)
        else -> ShaderType.propertyTypes + ShaderType.BUNDLE
    }

internal fun List<ShaderSocket>.freeKey(base: String, reserved: Set<String> = emptySet()): String {
    val used = mapTo(mutableSetOf(), ShaderSocket::name) + reserved
    val stem = base.ifBlank { "Field" }
    if (stem !in used) return stem
    return generateSequence(2) { it + 1 }.map { "$stem$it" }.first { it !in used }
}

internal val ShaderGraphNode.reservedKeys: Set<String>
    get() = if (type == MATERIAL_OUTPUT) setOf("Surface", SurfaceOutputs.VERTEX_OFFSET) else emptySet()

internal fun ShaderGraphNode.socketList(): List<ShaderSocket> =
    if (type == JOIN_BUNDLE && fields.isEmpty()) {
        ShaderNodeTypes.of(this)?.inputs(this).orEmpty().map { ShaderSocket(it.name, ShaderType.BUNDLE) }
    } else fields

internal fun ShaderGraphNode.newSocket(
    name: String,
    type: ShaderType,
    nested: List<ShaderSocket> = emptyList(),
): ShaderGraphNode {
    val pins = socketList()
    val key = pins.freeKey(name, reservedKeys)
    return copy(fields = pins + ShaderSocket(key, type, fields = nested))
}

/** A rename follows the links of the edited pin, even if an opposite pin has the same key. */
internal fun ShaderGraph.replaceSockets(
    updated: ShaderGraphNode,
    rename: Pair<String, String>? = null,
): ShaderGraph {
    val old = node(updated.id) ?: return this
    if (old == updated) return this
    val kind = ShaderNodeTypes.of(updated) ?: return this
    val inputs = kind.inputs(updated).mapTo(mutableSetOf()) { it.name }
    val outputs = kind.outputs.mapTo(mutableSetOf()) { it.name }
    fun key(name: String, side: SocketSide) =
        if (rename != null && name == rename.first && updated.extendSide == side) rename.second else name
    val newLinks = links.mapNotNull { link ->
        when (updated.id) {
            link.from -> key(link.output, SocketSide.OUTPUT).takeIf { it in outputs }?.let { link.copy(output = it) }
            link.to -> key(link.input, SocketSide.INPUT).takeIf { it in inputs }?.let { link.copy(input = it) }
            else -> link
        }
    }
    val previousKind = ShaderNodeTypes.of(old)
    val newValues = buildMap {
        for ((name, value) in old.values) {
            val newName = key(name, SocketSide.INPUT)
            val pin = kind.input(updated, newName) ?: continue
            if (previousKind?.input(old, name)?.type == pin.type) put(newName, value)
        }
    }
    val next = updated.copy(values = newValues)
    return copy(nodes = nodes.map { if (it.id == next.id) next else it }, links = newLinks)
}

internal fun ShaderGraph.replaceSocket(node: ShaderGraphNode, index: Int, socket: ShaderSocket): ShaderGraph {
    val fields = node.socketList().toMutableList()
    val old = fields.getOrNull(index) ?: return this
    if (socket.name.isBlank() || socket.name in node.reservedKeys ||
        fields.indices.any { it != index && fields[it].name == socket.name }) return this
    fields[index] = socket
    return replaceSockets(node.copy(fields = fields), old.name to socket.name)
}

internal fun ShaderGraph.callHints(node: ShaderGraphNode, types: ShaderGraphTypes): Map<String, List<ShaderSocket>> =
    node.fields.filter { it.type == ShaderType.BUNDLE }.mapNotNull { socket ->
        val link = linkInto(node.id, socket.name) ?: return@mapNotNull null
        socket.name to types.bundle(link.from, link.output)
    }.toMap()

internal fun ShaderGraph.separateFields(node: ShaderGraphNode, types: ShaderGraphTypes): List<ShaderSocket> {
    if (node.type != SEPARATE_BUNDLE) return emptyList()
    val link = linkInto(node.id, "Bundle") ?: return emptyList()
    return types.bundle(link.from, link.output)
}

/** The first attachment adopts the bundle's fields. Later connections keep the authored signature. */
internal fun ShaderGraph.connectPins(
    from: String, output: String, to: String, input: String, types: ShaderGraphTypes,
): ShaderGraph {
    if (from == to || dependsOn(from, to)) return this
    val source = node(from) ?: return this
    val destination = node(to) ?: return this
    val sourceKind = ShaderNodeTypes.of(source) ?: return this
    val destinationKind = ShaderNodeTypes.of(destination) ?: return this
    val sending = types.output(from, output) ?: sourceKind.output(output)?.type?.fixed
    val receiving = types.input(to, input) ?: destinationKind.input(destination, input)?.type?.fixed
    val carried = sending ?: receiving ?: destination.socketTypes.singleOrNull() ?: ShaderType.FLOAT
    val nested = if (carried == ShaderType.BUNDLE) types.bundle(from, output) else emptyList()
    var graph = this
    val outputKey = if (output == ExtendPin) {
        if (source.extendSide != SocketSide.OUTPUT || carried !in source.socketTypes) return this
        val updated = source.newSocket(input, carried)
        graph = graph.replaceSockets(updated)
        updated.fields.last().name
    } else output
    val inputKey = if (input == ExtendPin) {
        if (destination.extendSide != SocketSide.INPUT || carried !in destination.socketTypes) return this
        val key = if (source.type == PROPERTY) source.options["property"] ?: outputKey else outputKey
        val updated = destination.newSocket(key, carried, nested)
        graph = graph.replaceSockets(updated)
        updated.fields.last().name
    } else input
    if (destination.type == SEPARATE_BUNDLE && destination.fields.isEmpty() && nested.isNotEmpty()) {
        graph = graph.replaceSockets(destination.copy(fields = nested))
    }
    return graph.withLink(from, outputKey, to, inputKey)
}
