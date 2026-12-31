package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.graph.GraphPin
import ru.hollowhorizon.hollowengine.client.ui.graph.GraphRect

/** Project a literal input onto the public interface without replacing a live expression. */
internal fun ShaderGraph.exposedProperty(
    node: ShaderGraphNode, input: String, types: ShaderGraphTypes,
    lookup: (String) -> ShaderGraph? = ShaderMaterials::read,
): ShaderGraphProperty? {
    if (target == ShaderTarget.FUNCTION || linkInto(node.id, input) != null) return null
    val current = node.withCurrentDefaults(lookup)
    val kind = ShaderNodeTypes.of(current) ?: return null
    if (kind.id == ShaderNodeLibrary.REROUTE) return null
    val pin = kind.input(current, input) ?: return null
    val resolved = types.input(node.id, input)?.takeIf { it.isValue } ?: return null
    if (input !in node.values && input in inheritedPins(node, kind, types)) return null
    val called = if (node.type == ShaderNodeLibrary.FUNCTION_CALL) node.options["path"]?.let(lookup)?.property(input) else null
    val label = current.fields.firstOrNull { it.name == input }?.label.orEmpty()
    val name = freePropertyName(input)
    if (resolved == ShaderType.TEXTURE) {
        if (called == null || called.texture.isBlank()) {
            if (target != ShaderTarget.SURFACE || property(ModelProperties.ALBEDO) != null) return null
            return ModelProperties.albedo
        }
        return called.copy(name = name, conditions = emptyList())
    }
    if (pin.fallback != null) return null
    val type = if (pin.color && resolved.width >= 3) ShaderType.COLOR else resolved
    val raw = node.values[input] ?: pin.default
    val values = List(type.width) { index ->
        if (index >= resolved.width) 1f else raw.getOrElse(index) { raw.lastOrNull() ?: 0f }
    }
    val source = called ?: kind.shading?.fields?.firstOrNull { it.name == input }
        ?.parameters?.firstOrNull { it.name == input && it.type == type }
    return source?.takeIf { it.type == type }?.copy(name = name, default = values, conditions = emptyList())
        ?: ShaderGraphProperty(name, type, values, label = label)
}

/** One edit owns the declaration, reference node and edge, including group membership. */
internal fun ShaderGraph.withExposedProperty(
    pin: GraphPin, property: ShaderGraphProperty, types: ShaderGraphTypes, occupied: Collection<GraphRect>,
): ShaderGraph {
    if (pin.output || node(pin.node) == null || linkInto(pin.node, pin.name) != null || this.property(property.name) != null) return this
    val id = freeNodeId(ShaderNodeLibrary.PROPERTY)
    val reference = ShaderGraphNode(id, ShaderNodeLibrary.PROPERTY, options = mapOf("property" to property.name))
    val box = ShaderNodeLayout.of(this, reference, checkNotNull(ShaderNodeTypes.of(reference)), types)
    val gap = ShaderNodeLayout.ROW
    val x = pin.x - box.width - gap * 2f
    var y = pin.y - box.pins.single().y
    for (rect in occupied.sortedBy { it.y }) {
        if (rect.expanded(gap, gap).intersects(GraphRect(x, y, box.width, box.height))) y = rect.y + rect.height + gap
    }
    val changed = withProperty(property).withNode(reference.copy(x = x, y = y)).withLink(id, "Out", pin.node, pin.name)
    val group = groupOf(pin.node) ?: return changed
    return changed.withMembership(setOf(id), group.id)
}
