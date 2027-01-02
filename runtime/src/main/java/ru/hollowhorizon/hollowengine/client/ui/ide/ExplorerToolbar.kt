package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.*
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.asset.AssetManagerLang
import ru.hollowhorizon.hollowengine.client.ui.ide.asset.AssetResourceFilter
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import kotlin.math.roundToInt
import ru.hollowhorizon.hollowengine.generated.Assets

internal const val ExplorerStyle = Assets.Hollowengine.Ui.Styles.EXPLORER_ID
internal const val ExplorerIcons = "hollowengine:textures/gui/icons/"
internal data class ExplorerHeader(val catalog: ExplorerCatalog, val loading: Boolean, val errors: List<String>)

@Composable
internal fun ExplorerToolbar(
    state: ExplorerController,
    filter: UiTreeFilterState,
    focusFilter: (String) -> Unit,
    project: ExplorerMenuBuilder.() -> Unit,
) {
    val header = state.header
    val catalog = header?.catalog
    val options = state.options
    val view = state.view
    val narrow = state.width < 310f
    Row(tags = listOf("panel-actions"), modifier = Modifier.style(ExplorerStyle).alignItems(vertical = UiAlign.CENTER)) {
        if (filter.expanded) {
            LaunchedEffect(filter.inputId) { focusFilter(filter.inputId) }
            val space = state.width - if (narrow) 112f else 208f
            TextField(
                id = filter.inputId,
                value = filter.query,
                placeholder = "$ExplorerLang.search".lang,
                onChange = { filter.query = it },
                tags = listOf("explorer-search-input"),
                modifier = Modifier.size(space.coerceIn(62f, 260f).px, 22.px).onKeyInput(100) { input ->
                    if (input.key == GLFW.GLFW_KEY_ESCAPE || HollowKeys.FIND.matches(input)) {
                        if (!input.repeat) filter.close()
                        input.consume()
                    }
                },
            )
            PanelActionButton("explorer-close-search", "${ExplorerIcons}cross.svg", "$ExplorerLang.close_search".lang, onClick = filter::close)
        } else {
            PanelActionButton("explorer-search", "${ExplorerIcons}search.svg",
                HollowKeys.FIND.hint("$ExplorerLang.search".lang), onClick = filter::open)
        }
        if (!narrow || !filter.expanded) {
            if (catalog != null) {
                ExplorerMenuButton("view", "explorer/${view.key}", "$ExplorerLang.view".lang) {
                    ExplorerView.entries.forEach { mode ->
                        choice("$ExplorerLang.${mode.key}".lang, view == mode) { state.changeView(mode, catalog) }
                    }
                    section {
                        if (view == ExplorerView.TILES) {
                            slider("$ExplorerLang.scale".lang, UiDropdownSlider(
                                state.tileSize, MinTileSize, MaxTileSize, 1f,
                                valueLabel = { "${it.roundToInt()} px" }, onChange = state::resizeTiles,
                            ))
                        }
                        if (view != ExplorerView.TREE) {
                            check("$ExplorerLang.sidebar".lang, state.sidebarVisible) {
                                state.sidebarVisible = !state.sidebarVisible
                            }
                        }
                    }
                }
                ExplorerMenuButton("sort", "explorer/sort", "$ExplorerLang.sort_group".lang, options.grouped) {
                    ExplorerSort.entries.forEach { sort ->
                        choice("$ExplorerLang.${sort.key}".lang, options.sort == sort) {
                            state.options = options.copy(sort = sort)
                        }
                    }
                    section {
                        check("$ExplorerLang.descending".lang, options.descending) {
                            state.options = options.copy(descending = !options.descending)
                        }
                        check("$ExplorerLang.group".lang, options.grouped) { state.regroup(catalog) }
                    }
                }
                val filtered = options.type != null || options.resourceFilter != AssetResourceFilter.ALL
                ExplorerMenuButton("filter", "explorer/filter", "$ExplorerLang.filters".lang, filtered) {
                    if (filtered) section {
                        action("$ExplorerLang.reset".lang) {
                            state.options = options.copy(type = null, resourceFilter = AssetResourceFilter.ALL)
                        }
                    }
                    submenu("$ExplorerLang.filter".lang, search = "$ExplorerLang.find_type".lang) {
                        choice("$ExplorerLang.all".lang, options.type == null) { state.options = options.copy(type = null) }
                        catalog.availableTypes.forEach { type ->
                            choice(typeLabel(type), options.type == type, catalog.typeSearch[type]) {
                                state.options = options.copy(type = type)
                            }
                        }
                    }
                    submenu("$ExplorerLang.resource_filter".lang) {
                        AssetResourceFilter.entries.forEach { option ->
                            choice(option.labelKey.lang, options.resourceFilter == option) {
                                state.options = options.copy(resourceFilter = option)
                            }
                        }
                    }
                }
                RefreshButton(header, state::refresh)
            }
            ExplorerMenuButton("project", "options", "$ExplorerLang.project_actions".lang, block = project)
        }
    }
}

@Composable
internal fun ExplorerMenuButton(
    key: String,
    icon: String,
    hint: String,
    active: Boolean = false,
    block: ExplorerMenuBuilder.() -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    var anchor by remember { mutableStateOf(UiRect.Zero) }
    val id = "explorer-$key"
    IconButton(
        "${ExplorerIcons}$icon.svg", if (open) null else hint, id = id, active = active || open,
        tags = listOf("panel-action"), modifier = Modifier.onPlaced { anchor = it },
    ) { open = !open }
    if (open) ContextMenu(id, anchor, explorerMenu(block), onExpandedChange = { open = it })
}

@Composable
private fun RefreshButton(header: ExplorerHeader, refresh: () -> Unit) {
    var angle by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(header.loading) {
        if (header.loading) {
            val start = withFrameNanos { it }
            while (true) withFrameNanos { now ->
                angle = ((now - start) % 1_000_000_000L) * 360f / 1_000_000_000L
            }
        } else angle = 0f
    }
    val hint = when {
        header.errors.isNotEmpty() -> header.errors.joinToString("\n")
        header.loading -> "$ExplorerLang.loading".lang
        else -> AssetManagerLang.REFRESH.lang
    }
    Box(
        id = "explorer-refresh",
        tags = listOfNotNull("icon-button", "panel-action", "active".takeIf { header.loading },
            "explorer-error".takeIf { header.errors.isNotEmpty() }),
        modifier = Modifier.input(hoverable = true, clickable = true).cursor(UiCursorShape.HAND)
            .tooltipOnHover(hint).onClick {
                if (it.isLeftButton() && !header.loading) refresh()
                it.consume()
            },
    ) {
        Image("${ExplorerIcons}reload.svg", tags = listOf("button-icon"),
            modifier = Modifier.align(UiAlign.CENTER, UiAlign.CENTER).rotate(z = angle).inputTransparent())
    }
}
