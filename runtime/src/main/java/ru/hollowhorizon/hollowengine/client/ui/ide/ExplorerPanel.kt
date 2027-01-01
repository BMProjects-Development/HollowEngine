package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.asset.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.EditorAssetRegistry
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.fromReadablePath

@Composable
internal fun ExplorerPanel(
    state: ExplorerController,
    projectName: String,
    filter: UiTreeFilterState,
    contributions: (ProjectContextMenu) -> List<HollowIdeProjectActionEntry>,
) {
    val model = state.model
    val options = state.options.copy(query = filter.query)
    val tree = model.tree
    val remote = state.remote.selected
    val recursive = options.recursive
    val registered = EditorAssetRegistry.registeredTypes
    val types = remember(registered, AssetManagerLifecycle.clientRevision) { ExplorerTypes(registered) }
    DisposableEffect(remote, recursive) {
        if (remote && recursive) state.remote.indexRecursively(true)
        onDispose { if (remote && recursive) state.remote.indexRecursively(false) }
    }
    val snapshot by produceState<List<HollowIdeFileNode>?>(null, remote, recursive, tree.revision) {
        value = if (!remote && recursive) withContext(Dispatchers.IO) { tree.snapshot() } else null
    }
    val projectRows by remember(state, projectName, remote, recursive, types) {
        derivedStateOf {
            if (remote) state.remote.tree("", recursive).map(::remoteRow)
            else (if (recursive) snapshot else null).orEmpty().ifEmpty { tree.visible("") }
                .map { localRow(model.treeItem(if (it.depth == 0) tree.root else it, projectName)) }
        }
    }
    val expanded = state.assets.expanded.toMap().keys
    val rows = mutableListOf<List<ExplorerRow>>(projectRows)
    var loading = recursive && (if (remote) state.remote.indexLoading else snapshot == null)
    val errors = mutableListOf<String>()
    val scopes = if (AssetManagerLifecycle.serverAvailable) AssetResourceScope.entries else listOf(AssetResourceScope.CLIENT)
    for (scope in scopes) key(scope) {
        val root = resourceRoot(scope)
        val active = root in expanded || options.query.isNotBlank() || options.type != null
        val resources = if (active) explorerResources(state.assets, scope, recursive, tree.revision) else null
        if (resources?.loading == true) loading = true
        resources?.error?.let { errors += it.lang }
        val full = recursive || options.resourceFilter != AssetResourceFilter.ALL
        rows += remember(resources?.index, resources?.remote, expanded, full) {
            resourceRows(scope, resources, expanded, full)
        }
    }
    val catalog = remember(rows, options, expanded, types) {
        ExplorerCatalog(rows.flatten(), options, expanded, types.search, types::classify)
    }
    SideEffect { state.header = ExplorerHeader(catalog, loading, errors) }
    val request = model.treeReveal
    LaunchedEffect(request, remote) {
        if (request != null && !remote) {
            if (catalog.row(request.itemId) == null) {
                filter.close()
                state.options = state.options.copy(type = null, grouped = false)
            }
            state.showProjectFile(request.itemId, catalog)
            model.treeReveal = null
        }
    }
    val reveal = state.reveal
    val target = catalog.row(reveal?.itemId)
    LaunchedEffect(reveal, target?.id) {
        if (reveal != null && target != null) state.showSelection(catalog, reveal.itemId)
    }
    val zoom = Modifier.onScroll { event ->
        if (event.modifiers and GLFW.GLFW_MOD_CONTROL != 0 && event.rawScrollY != 0f) {
            state.zoom(event.rawScrollY, catalog)
            event.consume()
        }
    }
    val directory = catalog.row(state.folder)
    LaunchedEffect(remote) { if (!remote && state.selected?.startsWith("remote:") == true) state.resetSource() }
    val background = directory?.payload
    val dropPath = when {
        remote -> null
        state.view == ExplorerView.TREE -> ""
        background is ExplorerEntry.Local -> background.path
        else -> null
    }
    val dropId = "ide-project-root-drop"
    val drag = LocalDragAndDrop.current
    val highlighted = drag?.hoveredTargetId == dropId && drag.canDrop
    val drop = if (dropPath == null) Modifier else Modifier.dropTarget(
        id = dropId,
        accepts = { (it.payload as? HollowIdeExternalFileDrag)?.canImportInto(dropPath.fromReadablePath()) == true },
        onDrop = { item, _, _ ->
            val files = item.payload as? HollowIdeExternalFileDrag
            files != null && state.project.importFiles(files.files, dropPath)
        },
    )
    Row(
        id = "explorer-panel",
        tags = listOfNotNull("ide-panel", "project-tree-panel", "drop-target".takeIf { highlighted }),
        modifier = Modifier.style(ExplorerStyle).size(100.percent, 100.percent).onPlaced { state.width = it.width }.then(drop),
    ) {
        if (state.view == ExplorerView.TREE) {
            UiTreeView(
                items = catalog.tree.map { it.copy(selected = state.isSelected(it)) },
                modifier = Modifier.size(100.percent, 100.percent),
                onToggle = state::toggle,
                onSelect = state::select,
                fillRowWidth = false,
                scrollState = state.scroll,
                scrollModifier = zoom,
                rowModifier = { Modifier.explorerTooltip(it, catalog.typeOf(it)) },
                reveal = reveal?.takeIf { target != null && catalog.tree.any { it.id == target.id } },
                onRevealed = { if (state.reveal == reveal) state.reveal = null },
                dragItem = state::drag,
                canDrop = state::accepts,
                onDrop = state::drop,
            )
        } else {
            if (state.sidebarVisible) ExplorerSidebar(state, catalog, zoom)
            Column(modifier = Modifier.size(0.px, 100.percent).grow(1f).clip()) {
                ExplorerBreadcrumbs(state, catalog.crumbs(directory?.id))
                ExplorerGrid(state, directory?.id, catalog, zoom, loading)
            }
        }
        state.Menus(catalog, contributions)
    }
}

internal fun ExplorerController.isSelected(row: ExplorerRow): Boolean = when (val entry = row.payload) {
    is ExplorerEntry.Local -> projectActive && entry.path in model.selectedTreePaths
    is ExplorerEntry.Remote -> projectActive && remote.selectedPath == entry.path
    else -> selected == row.id
}
