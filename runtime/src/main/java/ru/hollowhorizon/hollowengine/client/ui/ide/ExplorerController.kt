package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.*
import net.minecraft.client.Minecraft
import org.lwjgl.glfw.GLFW
import kotlin.math.pow
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.asset.*
import ru.hollowhorizon.hollowengine.client.ui.ide.remote.RemoteProjectPanelController
import ru.hollowhorizon.hollowengine.client.ui.ide.remote.RemoteProjectWorkspace
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollHandle
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.fromReadablePath
import ru.hollowhorizon.hollowengine.generated.Lang

internal class ExplorerController(
    val model: HollowIdeModel,
    val project: HollowIdeProjectController,
    val remote: RemoteProjectWorkspace,
    val remotePanel: RemoteProjectPanelController,
    private val focus: () -> Unit,
    private val open: (AssetResourceScope, AssetFile, ByteArray?, Boolean) -> Unit,
    private val overrideAsset: (AssetResourceScope, AssetFile) -> Unit,
    private val hide: (AssetResourceScope, AssetFile) -> Unit,
    private val restore: (AssetResourceScope, AssetFile) -> Unit,
) {
    val assets = AssetManagerState()
    var options by mutableStateOf(ExplorerOptions())
    var view by mutableStateOf(ExplorerView.TREE)
        private set
    var tileSize by mutableFloatStateOf(64f)
        private set
    var sidebarVisible by mutableStateOf(true)
    var sidebarWidth by mutableFloatStateOf(138f)
    val navigationScroll = UiScrollHandle()
    val folded = mutableStateMapOf<String, Boolean>()
    var width by mutableFloatStateOf(0f)
    var header by mutableStateOf<ExplorerHeader?>(null)
    var folder by mutableStateOf<String?>(null)
        private set
    var selected by mutableStateOf<String?>(null)
        private set
    var projectActive by mutableStateOf(true)
        private set
    var reveal by mutableStateOf<UiTreeReveal?>(null)
    val scroll = UiScrollHandle()
    private val grids = ExplorerGridStates()
    private val clicks = DoubleClickTracker()
    private var revision = 0
    private var context by mutableStateOf<Pair<ExplorerRow, UiRect>?>(null)

    fun gridState(id: String?) = grids[id]

    fun resetSource() {
        dismiss()
        folder = null
        selected = null
        grids.clear()
        folded.clear()
        projectActive = true
        reveal = null
    }

    fun refresh() {
        if (remote.selected) remote.refresh() else model.tree.refresh()
        assets.refresh()
        dismiss()
    }

    fun resizeTiles(size: Float) {
        tileSize = size.coerceIn(MinTileSize, MaxTileSize)
        selected?.takeUnless { it == folder }?.let { reveal = UiTreeReveal(it, ++revision) }
    }

    fun zoom(delta: Float, catalog: ExplorerCatalog) {
        if (delta == 0f) return
        val larger = delta > 0f
        when (view) {
            ExplorerView.TREE -> if (larger) changeView(ExplorerView.LIST, catalog)
            ExplorerView.LIST -> if (larger) {
                resizeTiles(MinTileSize)
                changeView(ExplorerView.TILES, catalog)
            } else changeView(ExplorerView.TREE, catalog)
            ExplorerView.TILES -> if (!larger && tileSize <= MinTileSize) {
                changeView(ExplorerView.LIST, catalog)
            } else resizeTiles(tileSize * 1.15f.pow(delta))
        }
    }

    fun toggleBranch(row: ExplorerRow) {
        if (folded.remove(row.id) != null) return
        if (row.expanded) folded[row.id] = true else expand(row)
    }

    fun changeView(next: ExplorerView, catalog: ExplorerCatalog) {
        if (next == view) return
        val row = catalog.row(selected)
        if (view == ExplorerView.TREE && row != null) {
            if (row.hasChildren && row.expanded) enter(row)
            else folder = catalog.parent(row.id)
        }
        if (next != ExplorerView.TREE && row == null && folder == null) {
            catalog.contents(null).firstOrNull()?.let(::enter)
        }
        view = next
        selected?.takeUnless { next != ExplorerView.TREE && it == folder }?.let { reveal = UiTreeReveal(it, ++revision) }
        dismiss()
    }

    fun regroup(catalog: ExplorerCatalog) {
        val row = catalog.row(selected)
        val root = catalog.crumbs(selected ?: folder).firstOrNull()
        options = options.copy(grouped = !options.grouped)
        root?.let(::expand)
        folder = root?.id
        if (row != null && !row.payload.directory) {
            if (!options.grouped) expandPath(row)
            reveal = UiTreeReveal(row.id, ++revision)
        }
    }

    private fun expandPath(row: ExplorerRow) {
        when (val entry = row.payload) {
            is ExplorerEntry.Local -> {
                model.tree.expandTo(entry.path)
            }
            is ExplorerEntry.Remote -> {
                var prefix = ""
                entry.path.split('/').dropLast(1).forEach {
                    prefix = if (prefix.isEmpty()) it else "$prefix/$it"
                    remote.expand(prefix)
                }
            }
            is ExplorerEntry.Resource -> entry.file?.let { file ->
                AssetDirectory(file.location.namespace, file.directoryPath).ancestors().forEach {
                    assets.expanded["${resourceRoot(entry.scope)}:folder:${it.key}"] = true
                }
            }
            is ExplorerEntry.Group -> Unit
        }
    }

    fun showProjectFile(id: String, catalog: ExplorerCatalog) {
        projectActive = true
        selected = id
        folder = catalog.parent(id)
        reveal = UiTreeReveal(id, ++revision)
    }

    fun showSelection(catalog: ExplorerCatalog, id: String) {
        if (catalog.row(id) == null) return
        val parent = catalog.parent(id)
        catalog.crumbs(parent).forEach { folded.remove(it.id) }
        if (options.grouped && parent != null) assets.expanded[parent] = true
        if (view != ExplorerView.TREE) folder = parent
    }

    fun home() {
        reveal = null
        folder = null
        selected = null
        projectActive = false
        dismiss()
    }

    private fun dismiss() {
        project.dismissMenu()
        remotePanel.dismissMenu()
        context = null
    }

    private fun activate(row: ExplorerRow) {
        reveal = null
        focus()
        dismiss()
        selected = row.id
        projectActive = row.payload is ExplorerEntry.Local || row.payload is ExplorerEntry.Remote
    }

    fun toggle(row: ExplorerRow) {
        activate(row)
        when (val entry = row.payload) {
            is ExplorerEntry.Local -> project.toggle(entry.item)
            is ExplorerEntry.Remote -> {
                remote.selectedPath = entry.path
                remote.toggle(entry.path)
            }
            else -> if (assets.expanded[row.id] == true) assets.expanded.remove(row.id) else expand(row)
        }
    }

    private fun expand(row: ExplorerRow) {
        when (val entry = row.payload) {
            is ExplorerEntry.Local -> model.tree.expandTo(entry.path)
            is ExplorerEntry.Remote -> remote.expand(entry.path)
            is ExplorerEntry.Resource -> {
                assets.expanded[row.id] = true
                if (entry.remote && entry.folder != null) RemoteServerAssetState.requestDirectory(entry.folder)
            }
            is ExplorerEntry.Group -> assets.expanded[row.id] = true
        }
    }

    fun enter(row: ExplorerRow) {
        activate(row)
        val ancestors = header?.catalog?.crumbs(row.id).orEmpty().dropLast(1)
        for (ancestor in ancestors) {
            folded.remove(ancestor.id)
            if (ancestor.payload is ExplorerEntry.Resource && assets.expanded[ancestor.id] != true ||
                ancestor.payload is ExplorerEntry.Remote && !ancestor.payload.node.expanded
            ) expand(ancestor)
        }
        folded.remove(row.id)
        expand(row)
        folder = row.id
        when (val entry = row.payload) {
            is ExplorerEntry.Local -> model.select(entry.item.payload)
            is ExplorerEntry.Remote -> remote.selectedPath = entry.path
            else -> Unit
        }
    }

    fun select(row: ExplorerRow, event: UiEvent) {
        activate(row)
        val navigate: (() -> Unit)? = if (view == ExplorerView.TREE) null else ({ enter(row) })
        when (val entry = row.payload) {
            is ExplorerEntry.Local -> project.select(entry.item, event, navigate)
            is ExplorerEntry.Remote -> remotePanel.click(entry.node, event, navigate)
            else -> when {
                event.isRightButton() -> {
                    clicks.reset()
                    context = row to UiRect(event.x, event.y, 0f, 0f)
                }
                event.isLeftButton() && clicks.isDoubleClick(row.id) -> openRow(row)
            }
        }
        event.consume()
    }

    private fun openRow(row: ExplorerRow, text: Boolean = false) {
        if (row.payload.directory) {
            if (view == ExplorerView.TREE) toggle(row) else enter(row)
            return
        }
        val entry = row.payload as? ExplorerEntry.Resource ?: return
        val file = entry.file ?: return
        assets.localErrors.remove(entry.scope)
        if (!entry.remote) open(entry.scope, file, null, text)
        else RemoteServerAssetState.requestFile(file) { bytes, error ->
            if (error == null) open(entry.scope, file, bytes, text)
            else assets.localErrors[entry.scope] = error
        }
    }

    fun shortcut(key: Int, modifiers: Int): Boolean {
        if (key == GLFW.GLFW_KEY_F5) {
            refresh()
            return true
        }
        if (key == GLFW.GLFW_KEY_ESCAPE && context != null) {
            dismiss()
            return true
        }
        return false
    }

    @Composable
    fun Menus(catalog: ExplorerCatalog, contributions: (ProjectContextMenu) -> List<HollowIdeProjectActionEntry>) {
        if (remote.selected) remotePanel.Menus() else HollowIdeProjectContextMenu(project, contributions) {
            val row = catalog.row(selected)
            if (row != null && !row.payload.directory && row.hasChildren && view != ExplorerView.TREE) {
                action("$ExplorerLang.contents".lang) { enter(row) }
            }
            if (options.grouped && row != null && !row.payload.directory) {
                action("$ExplorerLang.show_folder".lang) { regroup(catalog) }
            }
        }
        val (row, anchor) = context ?: return
        ExplorerContextMenu(anchor, ::dismiss) {
            action(AssetManagerLang.OPEN.lang) { openRow(row) }
            val entry = row.payload as? ExplorerEntry.Resource ?: return@ExplorerContextMenu
            val file = entry.file
            if (file != null && options.grouped) {
                action("$ExplorerLang.show_folder".lang) { regroup(catalog) }
            }
            if (file != null && file.name.endsWith(".json", true)) {
                action(AssetManagerLang.OPEN_AS_TEXT.lang) { openRow(row, true) }
            }
            action(Lang.Hollowengine.Gui.Ide.Project.COPY_PATH.lang, ProjectMenuIcons.COPY) {
                Minecraft.getInstance().keyboardHandler.clipboard = file?.location?.toString() ?: entry.path
            }
            if (file != null && !entry.remote && !remote.selected) section {
                val local = file.state == AssetResourceState.OVERRIDDEN || file.state == AssetResourceState.PROJECT
                val label = when (file.state) {
                    AssetResourceState.PROJECT -> "$ExplorerLang.edit_local".lang
                    AssetResourceState.OVERRIDDEN -> AssetManagerLang.EDIT_OVERRIDE.lang
                    else -> AssetManagerLang.OVERRIDE_RESOURCE.lang
                }
                action(label) {
                    overrideAsset(entry.scope, file)
                    if (!local) assets.refresh()
                }
                if (file.state == AssetResourceState.UNTOUCHED) {
                    action(AssetManagerLang.HIDE_RESOURCE.lang) {
                        hide(entry.scope, file)
                        assets.refresh()
                    }
                }
                if (file.state == AssetResourceState.OVERRIDDEN || file.state == AssetResourceState.HIDDEN) {
                    submenu(AssetManagerLang.RESTORE_RESOURCE.lang) {
                        action("$ExplorerLang.confirm_restore".lang) {
                            restore(entry.scope, file)
                            assets.refresh()
                        }
                    }
                }
            }
        }
    }

    fun drag(row: ExplorerRow): UiDragItem? = when (val entry = row.payload) {
        is ExplorerEntry.Local -> entry.item.payload.takeIf { it.path.isNotEmpty() }?.let { node ->
            UiDragItem(
                HollowIdeFileDrag(node.path, node.isDirectory), row.icon, row.label,
                externalFiles = if (node.isVirtual) emptyList() else model.exportFiles(model.selectedOr(node.path)),
            )
        }
        is ExplorerEntry.Remote -> remotePanel.drag(entry.node, row.icon)
        is ExplorerEntry.Resource -> entry.file?.let {
            UiDragItem(HollowIdeFileDrag(entry.path, resource = true), row.icon, row.label)
        }
        is ExplorerEntry.Group -> null
    }

    fun accepts(row: ExplorerRow, drag: UiDragItem): Boolean {
        val entry = row.payload
        if (entry is ExplorerEntry.Remote) return remotePanel.accepts(entry.node, drag)
        val target = (entry as? ExplorerEntry.Local)?.item?.payload ?: return false
        return when (val file = drag.payload) {
            is HollowIdeExternalFileDrag -> file.canImportInto(target.companionDropDirectoryPath.fromReadablePath())
            is HollowIdeFileDrag -> !file.resource && file.path != target.path && (
                    target.isDirectory && !target.path.startsWith(file.path + "/") ||
                    target.canAcceptCompanionDrop && !file.isDirectory &&
                            file.path.substringBeforeLast('/', "") != target.companionDropDirectoryPath)
            else -> false
        }
    }

    fun drop(row: ExplorerRow, drag: UiDragItem): Boolean {
        if (!accepts(row, drag)) return false
        val entry = row.payload
        if (entry is ExplorerEntry.Remote) return remotePanel.drop(entry.node, drag)
        val target = (entry as ExplorerEntry.Local).item.payload
        return when (val file = drag.payload) {
            is HollowIdeExternalFileDrag -> project.importFiles(file.files, target.companionDropDirectoryPath)
            is HollowIdeFileDrag -> project.moveInto(file.path, target.companionDropDirectoryPath)
            else -> false
        }
    }
}
