package ru.hollowhorizon.hollowengine.client.ui.ide

import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentLabels
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.common.scene.ComponentRegistry
import ru.hollowhorizon.hollowengine.common.scene.ComponentType

/** Use the registered type for both base components and their sided runtime implementations. */
internal fun componentItems(
    choices: List<Any>, enabled: Boolean = true, onPick: (Any) -> Unit,
): List<UiDropdownItem> = categorizedItems(choices, { ComponentRegistry.ofOrNull(it::class) }, enabled, onPick)

internal fun componentTypeItems(
    choices: List<ComponentType<*>>, onPick: (ComponentType<*>) -> Unit,
): List<UiDropdownItem> = categorizedItems(choices, { it }, true, onPick)

private fun <T> categorizedItems(
    choices: List<T>, typeOf: (T) -> ComponentType<*>?, enabled: Boolean, onPick: (T) -> Unit,
): List<UiDropdownItem> {
    val groups = linkedMapOf<String, MutableList<UiDropdownItem>>()
    for (value in choices) {
        val type = typeOf(value) ?: continue
        val descriptor = type.codec.descriptor
        if (ComponentLabels.isHidden(descriptor)) continue
        val group = ComponentLabels.category(descriptor) ?: "hollowengine.gui.component_categories.other"
        val icon = ComponentLabels.componentIcon(descriptor) ?: PartIcons.ATTACHMENT
        groups.getOrPut(group) { mutableListOf() } += UiDropdownItem(
            ComponentLabels.componentName(type.id, descriptor), mark = UiMenuParts.icon(icon), enabled = enabled,
        ) { onPick(value) }
    }
    if (groups.size == 1) return groups.values.single().sortedBy { it.label }
    return groups.map { (key, items) ->
        UiDropdownItem(ComponentLabels.translate(key), mark = items.first().mark,
            children = items.sortedBy { it.label }, enabled = enabled)
    }.sortedBy { it.label }
}
