package ru.hollowhorizon.hollowengine.client.ui.ide

import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentLabels
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.common.scene.ComponentType
import ru.hollowhorizon.hollowengine.generated.Lang

internal fun componentTypeItems(
    choices: List<ComponentType<*>>, enabled: Boolean = true, onPick: (ComponentType<*>) -> Unit,
): List<UiDropdownItem> {
    val groups = linkedMapOf<String, MutableList<UiDropdownItem>>()
    for (type in choices) {
        val descriptor = type.codec.descriptor
        if (ComponentLabels.isHidden(descriptor)) continue
        val group = ComponentLabels.category(descriptor) ?: Lang.Hollowengine.Gui.ComponentCategories.OTHER
        val icon = ComponentLabels.componentIcon(descriptor) ?: PartIcons.ATTACHMENT
        groups.getOrPut(group) { mutableListOf() } += UiDropdownItem(
            ComponentLabels.componentName(type.id, descriptor), mark = UiMenuParts.icon(icon), enabled = enabled,
        ) { onPick(type) }
    }
    if (groups.size == 1) return groups.values.single().sortedBy { it.label }
    return groups.map { (key, items) ->
        UiDropdownItem(ComponentLabels.translate(key), mark = items.first().mark,
            children = items.sortedBy { it.label }, enabled = enabled)
    }.sortedBy { it.label }
}
