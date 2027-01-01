package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.ui.UiPopupAlignment
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.widgets.*

@DslMarker
internal annotation class ExplorerMenuDsl

@ExplorerMenuDsl
internal class ExplorerMenuBuilder {
    private val entries = mutableListOf<UiDropdownItem>()
    private var separate = false

    fun section(block: ExplorerMenuBuilder.() -> Unit) {
        separate = entries.isNotEmpty()
        block()
        separate = entries.isNotEmpty()
    }

    fun action(
        label: String,
        icon: String? = null,
        shortcut: String? = null,
        enabled: Boolean = true,
        run: () -> Unit,
    ) = add(UiDropdownItem(label, UiMenuParts.icon(icon), tail = UiMenuParts.shortcut(shortcut), enabled = enabled, onClick = run))

    fun choice(label: String, selected: Boolean, searchText: String? = null, run: () -> Unit) =
        add(UiDropdownItem(label, UiMenuParts.radio(selected), searchText = searchText, onClick = run))

    fun slider(label: String, slider: UiDropdownSlider) = add(UiDropdownItem.slider(label, slider))

    fun check(label: String, selected: Boolean, run: () -> Unit) =
        add(UiDropdownItem(label, UiMenuParts.check(selected), onClick = run))

    fun submenu(label: String, icon: String? = null, search: String? = null, block: ExplorerMenuBuilder.() -> Unit) {
        val children = explorerMenu(block)
        if (children.isNotEmpty()) add(UiDropdownItem(label, UiMenuParts.icon(icon), children = children, childSearch = search))
    }

    fun contribution(entry: HollowIdeProjectActionEntry) {
        if (entry.children.isEmpty()) action(entry.label, entry.icon, run = entry.run)
        else submenu(entry.label, entry.icon) { entry.children.forEach(::contribution) }
    }

    private fun add(item: UiDropdownItem) {
        entries += if (separate) item.copy(separatorBefore = true) else item
        separate = false
    }

    fun build(): List<UiDropdownItem> = entries.toList()
}

internal fun explorerMenu(block: ExplorerMenuBuilder.() -> Unit) = ExplorerMenuBuilder().apply(block).build()

@Composable
internal fun ExplorerContextMenu(anchor: UiRect, dismiss: () -> Unit, block: ExplorerMenuBuilder.() -> Unit) {
    ContextMenu(
        id = "explorer-context",
        anchorBounds = anchor,
        items = explorerMenu(block),
        alignment = UiPopupAlignment.Cursor,
        onExpandedChange = { if (!it) dismiss() },
    )
}
