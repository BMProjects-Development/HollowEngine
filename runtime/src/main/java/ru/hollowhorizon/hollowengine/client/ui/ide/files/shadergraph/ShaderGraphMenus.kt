package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

/** Resolved prototypes keep a function's interface in the same link menus as built-in nodes. */
internal fun addNodeItems(
    graph: ShaderGraph,
    owner: String,
    accepts: (ShaderGraphNode) -> Boolean = { true },
    onPick: (ShaderGraphNode) -> Unit,
): List<UiDropdownItem> {
    val items = LinkedHashMap<ShaderNodeCategory, MutableList<UiDropdownItem>>()
    val previous = mutableMapOf<ShaderNodeCategory, String>()
    val hasOutput = graph.nodes.any { ShaderNodeTypes.of(it)?.master?.target == graph.target }
    for (kind in ShaderNodeTypes.all) {
        if (kind.id == ShaderNodeLibrary.REROUTE || kind.id == ShaderNodeLibrary.FUNCTION_CALL) continue
        if (kind.master != null && (graph.target != kind.master.target || hasOutput)) continue
        if (kind.id == ShaderNodeLibrary.FUNCTION_INPUT &&
            (graph.target != ShaderTarget.FUNCTION || graph.nodes.any { it.type == kind.id })) continue
        if (graph.target == ShaderTarget.FUNCTION && kind.id == ShaderNodeLibrary.PROPERTY) continue
        if (graph.target != ShaderTarget.SURFACE && kind.category == ShaderNodeCategory.SHADING) continue
        if (graph.target == ShaderTarget.POST && (kind.id == ShaderNodeLibrary.BASE_SURFACE || kind.id == ShaderNodeLibrary.VOLUME_INFO)) continue
        if (!graph.target.inputs.containsAll(kind.reads) || !accepts(kind.prototype)) continue
        val group = items.getOrPut(kind.category) { mutableListOf() }
        val last = previous.put(kind.category, kind.group)
        group += UiDropdownItem(
            kind.title(), mark = UiMenuParts.icon(kind.displayIcon()),
            separatorBefore = last != null && kind.group != last,
        ) { onPick(kind.prototype) }
    }
    val calls = mutableListOf<UiDropdownItem>()
    for ((path, target) in ShaderMaterials.graphs.toSortedMap()) {
        if (path == owner || target.target == ShaderTarget.POST) continue
        if (target.target == ShaderTarget.SURFACE && graph.target == ShaderTarget.POST) continue
        val node = ShaderNodeLibrary.call(path, target)
        if (!accepts(node)) continue
        calls += UiDropdownItem(path, mark = UiMenuParts.icon(Assets.Hollowengine.Textures.Gui.Icons.Graph.ENTER_ID)) { onPick(node) }
    }
    val blank = ShaderGraphNode("call", ShaderNodeLibrary.FUNCTION_CALL)
    if (accepts(blank)) {
        calls += UiDropdownItem(Lang.Hollowengine.Gui.Shadergraph.Call.SELECT.lang, separatorBefore = calls.isNotEmpty()) { onPick(blank) }
    }
    if (calls.isNotEmpty()) items.getOrPut(ShaderNodeCategory.FUNCTION) { mutableListOf() }.addAll(calls)
    return ShaderNodeCategory.entries.mapNotNull { category ->
        val children = items[category] ?: return@mapNotNull null
        UiDropdownItem(
            graphText("category.${category.name.lowercase()}"), mark = UiMenuParts.icon(category.icon()), children = children,
            childSearch = Lang.Hollowengine.Gui.Shadergraph.Call.SELECT.lang.takeIf { category == ShaderNodeCategory.FUNCTION },
        )
    }
}

internal fun ShaderGraphNode.title(): String =
    if (type == ShaderNodeLibrary.FUNCTION_CALL) options["path"]?.substringAfterLast('/')?.substringAfter(':')
        ?.takeIf(String::isNotBlank) ?: Lang.Hollowengine.Gui.Shadergraph.Call.SELECT.lang
    else ShaderNodeTypes.of(type)?.title() ?: type.substringAfterLast('/')

internal fun ShaderType.title(): String = when (this) {
    ShaderType.COLOR -> Lang.Hollowengine.Gui.Shadergraph.Socket.COLOR.lang
    ShaderType.TEXTURE -> Lang.Hollowengine.Gui.Shadergraph.TEXTURE.lang
    ShaderType.BUNDLE -> "Bundle"
    ShaderType.BSDF -> "BSDF"
    ShaderType.VOLUME -> Lang.Hollowengine.Gui.Shadergraph.Pin.VOLUME.lang
    else -> glsl
}

/** User labels and canonical keys are independent. Built-in ports alone are translated. */
internal fun ShaderGraphNode.pinLabel(key: String, output: Boolean): String {
    val sockets = when {
        type == ShaderNodeLibrary.FUNCTION_CALL -> if (output) results else fields
        extendSide == (if (output) SocketSide.OUTPUT else SocketSide.INPUT) -> fields
        else -> emptyList()
    }
    sockets.firstOrNull { it.name == key }?.let { return it.label.ifBlank { key }.lang }
    val path = "hollowengine.gui.shadergraph.pin.${key.lowercase().replace(' ', '_')}"
    return path.lang.takeUnless { it == path } ?: key
}

internal fun ShaderGraphNode.canPreview(kind: ShaderNodeType): Boolean =
    if (kind.master?.target == ShaderTarget.FUNCTION) fields.any { it.type.isVector }
    else kind.master != null || kind.outputs.any { it.type.fixed?.isValue != false }

/** The values of a choice, each marked when it is the current one. */
internal fun choiceItems(option: ShaderOptionSpec, current: String, onPick: (String) -> Unit): List<UiDropdownItem> =
    option.values.map { value ->
        UiDropdownItem(
            optionValueTitle(option, value),
            mark = UiMenuParts.radio(value == current)
        ) { onPick(value) }
    }

/** Prefer an exact type to an implicitly convertible pin. */
internal fun ShaderGraphNode.inputFor(type: ShaderType, free: (String) -> Boolean = { true }): String? {
    val pins = ShaderNodeTypes.of(this)?.inputs(this)?.filter { free(it.name) } ?: return null
    return pins.firstOrNull { it.type.fixed == type }?.name ?: pins.firstOrNull { it.type.accepts(type) }?.name
        ?: ExtendPin.takeIf { extendSide == SocketSide.INPUT && type in socketTypes }
}

internal fun ShaderGraphNode.outputFor(pin: ShaderPinType, types: ShaderGraphTypes? = null): String? {
    val kind = ShaderNodeTypes.of(this) ?: return null
    fun typeOf(output: ShaderOutputSpec) = types?.output(id, output.name) ?: output.type.fixed
    if (pin.fixed != null) kind.outputs.firstOrNull { typeOf(it) == pin.fixed }?.let { return it.name }
    return kind.outputs.firstOrNull { output ->
        typeOf(output)?.let(pin::accepts) ?: (output.typeOf != null || pin.accepts(ShaderType.FLOAT))
    }?.name ?: ExtendPin.takeIf {
        extendSide == SocketSide.OUTPUT && (pin.fixed ?: ShaderType.FLOAT) in socketTypes
    }
}

/** The translated name of an option, or the option made readable. */
internal fun optionTitle(option: ShaderOptionSpec): String =
    option.titleKey.lang.takeIf { it != option.titleKey } ?: readable(option.name)

internal fun optionValueTitle(option: ShaderOptionSpec, value: String): String {
    val key = option.valueKey(value)
    return key.lang.takeIf { it != key } ?: readable(value)
}

private fun readable(name: String): String = name.replace('_', ' ').replaceFirstChar { it.uppercase() }

/** The translated title of a kind, or its id made readable when nothing translates it. */
internal fun ShaderNodeType.title(): String {
    val translated = titleKey.lang
    if (translated != titleKey) return translated
    return readable(id.substringAfterLast('/'))
}
