package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.minecraft.client.Minecraft
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.UiEvent
import ru.hollowhorizon.hollowengine.client.ui.notification.HollowNotifications
import ru.hollowhorizon.hollowengine.client.ui.notification.NotificationKind
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiTreeItem
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.fromReadablePath
import ru.hollowhorizon.hollowengine.common.utils.DesktopUtil
import java.io.File
import ru.hollowhorizon.hollowengine.generated.Lang

internal class HollowIdeProjectController(
    private val model: HollowIdeModel,
    private val focusProjectTree: () -> Unit,
    private val shortcutsActive: () -> Boolean,
    private val closeDockItem: (String) -> Unit,
    private val openFile: (HollowIdeOpenFile) -> Unit,
    private val pointerX: () -> Float,
    private val pointerY: () -> Float,
) {
    var contextMenu by mutableStateOf<ProjectContextMenu?>(null)
        private set
    var nameDialog by mutableStateOf<ProjectNameDialog?>(null)
        private set
    private var lastClickPath: String = ""
    private var lastClickAtMillis: Long = 0L

    fun dismissMenu() {
        contextMenu = null
    }

    fun toggle(item: UiTreeItem<HollowIdeFileNode>) {
        focusProjectTree()
        contextMenu = null
        model.toggle(item.payload)
    }

    fun select(item: UiTreeItem<HollowIdeFileNode>, event: UiEvent, enter: (() -> Unit)? = null) {
        focusProjectTree()
        val additive = event.modifiers and GLFW.GLFW_MOD_CONTROL != 0
        if (event.button == 1) {
            model.focusSelection(item.payload)
            if (item.payload.isVirtual) {
                contextMenu = ProjectContextMenu(
                    path = item.payload.path,
                    x = event.x,
                    y = event.y,
                    isVirtual = true,
                )
                nameDialog = null
                return
            }
            contextMenu = ProjectContextMenu(
                path = item.payload.path,
                x = event.x,
                y = event.y,
                canCreateScripts = isInsideScripts(item.payload.path),
                canCreateSoundEvents = canCreateSoundEvents(item.payload),
            )
            nameDialog = null
            return
        }
        contextMenu = null
        if (additive) {
            model.select(item.payload, additive = true)
            return
        }
        val doubleClick = isDoubleClick(item.payload.path)
        if (item.payload.path in model.selectedTreePaths) model.focusSelection(item.payload)
        else model.select(item.payload)
        if (!doubleClick) return
        rememberClick("")
        if (item.payload.isDirectory && enter != null) return enter()
        when (val result = model.open(item.payload)) {
            HollowIdeOpenResult.Directory -> Unit
            HollowIdeOpenResult.Unsupported -> HollowNotifications.warning(Lang.Hollowengine.Gui.Ide.File.UNSUPPORTED.lang(item.payload.path))
            is HollowIdeOpenResult.File -> openFile(result.file)
        }
    }

    fun createSoundEvents(path: String) {
        contextMenu = null
        when (val result = model.createSoundsFile(path)) {
            is HollowIdeOpenResult.File -> openFile(result.file)
            else -> HollowNotifications.error(Lang.Hollowengine.Gui.Ide.File.CREATE_SOUNDS_FAILED.lang)
        }
    }

    fun openCreateFileDialog(path: String) = openNameDialog(ProjectNameAction.CreateFile, path)

    fun openCreateFileDialog(directory: String, creation: IdeFileCreation) =
        openNameDialog(ProjectNameAction.CreateFile, directory, creation = creation)

    fun openCreateScriptDialog(path: String, template: HollowIdeScriptTemplate) =
        openNameDialog(ProjectNameAction.CreateFile, path, template)

    fun openCreateFolderDialog(path: String) = openNameDialog(ProjectNameAction.CreateFolder, path)

    fun openRenameDialog(path: String) = openNameDialog(ProjectNameAction.Rename, path)

    fun updateNameDialog(name: String) {
        nameDialog = nameDialog?.copy(name = name)
    }

    fun applyNameDialog() {
        val dialog = nameDialog ?: return
        val template = dialog.template
        val creation = dialog.fileCreation
        val result = when {
            creation != null -> createDocument(dialog, creation)
            template != null -> createScript(dialog, template)
            dialog.action == ProjectNameAction.CreateFile -> model.createFile(dialog.path, dialog.name)
            dialog.action == ProjectNameAction.CreateFolder -> model.createFolder(dialog.path, dialog.name)
            else -> rename(dialog)
        }
        if (result == HollowIdeFileOperationResult.Success) nameDialog = null else result.notifyFailure()
    }

    private fun createDocument(dialog: ProjectNameDialog, creation: IdeFileCreation): HollowIdeFileOperationResult {
        val input = dialog.name.trim()
        if (input.isBlank() || input == "." || input == ".." || input.any { it == '/' || it == '\\' }) {
            return HollowIdeFileOperationResult.InvalidName
        }
        val name = if (input.endsWith(creation.extension, ignoreCase = true)) input else input + creation.extension
        if (name.length == creation.extension.length) return HollowIdeFileOperationResult.InvalidName
        val result = model.createFileInDirectory(dialog.path, name, creation.content)
        if (result == HollowIdeFileOperationResult.Success) {
            (model.openFile(model.selectedTreePath) as? HollowIdeOpenResult.File)?.let { openFile(it.file) }
        }
        return result
    }

    private fun createScript(
        dialog: ProjectNameDialog,
        template: HollowIdeScriptTemplate,
    ): HollowIdeFileOperationResult {
        val name = template.fileName(dialog.name)
        val directory =
            if (dialog.path.fromReadablePath().isDirectory) dialog.path else dialog.path.substringBeforeLast('/', "")
        val path = if (directory.isBlank()) name else "$directory/$name"
        val result = model.createFile(dialog.path, name, template.render(path))
        if (result == HollowIdeFileOperationResult.Success) {
            (model.openFile(model.selectedTreePath) as? HollowIdeOpenResult.File)?.let { openFile(it.file) }
        }
        return result
    }

    fun cancelNameDialog() {
        nameDialog = null
    }

    fun copy(path: String = model.selectedTreePath, cut: Boolean = false) {
        val paths = model.selectedOr(path)
        model.copyToClipboard(paths, cut).notifyFailure()
        contextMenu = null
    }

    fun copyPath(path: String = model.selectedTreePath) {
        Minecraft.getInstance().keyboardHandler.clipboard = path
        contextMenu = null
    }

    fun pasteInto(path: String = model.selectedTreePath) {
        contextMenu = null
        val notice = HollowNotifications.progress(Lang.Hollowengine.Gui.Ide.File.PASTING.lang)
        model.pasteIntoAsync(path) { result ->
            val failure = result.failureMessage()
            if (failure == null) HollowNotifications.dismiss(notice)
            else HollowNotifications.finish(notice, failure, NotificationKind.ERROR)
        }
    }

    /** Imports a native file drop through the same serialized IO path as clipboard paste. */
    fun importFiles(files: List<File>, targetPath: String): Boolean {
        if (files.isEmpty()) return false
        contextMenu = null
        focusProjectTree()
        model.importFilesAsync(files, targetPath) { it.notifyFailure() }
        return true
    }

    /** Drag and drop inside the tree: moves [path] into the folder [targetPath] belongs to. */
    fun moveInto(path: String, targetPath: String): Boolean {
        if (path == targetPath) return false
        val result = model.moveInto(listOf(path), targetPath)
        result.notifyFailure()
        return result == HollowIdeFileOperationResult.Success
    }

    fun showInExplorer(path: String) {
        DesktopUtil.openInExplorer(path.fromReadablePath())
        contextMenu = null
    }

    fun delete(path: String = model.selectedTreePath) {
        val targets = model.selectedOr(path)
        val result = model.delete(targets)
        if (result == HollowIdeFileOperationResult.Success) {
            val what = targets.singleOrNull()?.substringAfterLast('/') ?: targets.size.toString()
            HollowNotifications.warning(Lang.Hollowengine.Gui.Ide.File.DELETED.lang.format(what))
        } else {
            result.notifyFailure()
        }
        contextMenu = null
    }

    fun handleNameDialogKey(key: Int): Boolean {
        if (nameDialog == null) return false
        return when (key) {
            GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                applyNameDialog()
                true
            }

            GLFW.GLFW_KEY_ESCAPE -> {
                cancelNameDialog()
                true
            }

            else -> false
        }
    }

    fun handleShortcut(key: Int, modifiers: Int): Boolean {
        if (!shortcutsActive()) return false
        return when (resolveProjectShortcut(key, modifiers, model.selectedTreePath.isNotBlank())) {
            ProjectShortcut.Copy -> {
                copy(cut = false)
                true
            }

            ProjectShortcut.Cut -> {
                copy(cut = true)
                true
            }

            ProjectShortcut.Paste -> {
                pasteInto()
                true
            }

            ProjectShortcut.Delete -> {
                delete()
                true
            }

            ProjectShortcut.Rename -> {
                openRenameDialog(model.selectedTreePath)
                true
            }

            ProjectShortcut.CreateFolder -> {
                openCreateFolderDialog(model.selectedTreePath)
                true
            }

            ProjectShortcut.CreateFile -> {
                openCreateFileDialog(model.selectedTreePath)
                true
            }

            null -> false
        }
    }

    fun overrideVirtualAnimation(path: String) {
        contextMenu = null
        val created = HollowIdeVirtualSubfiles.extractEditableCopy(path) ?: return
        model.tree.refresh()
        model.revealPath(created)
        val result = model.openFile(created)
        if (result is HollowIdeOpenResult.File) openFile(result.file)
    }

    fun hasOpenPopup(): Boolean {
        return contextMenu != null || nameDialog != null
    }

    fun closePopups(): Boolean {
        val changed = hasOpenPopup()
        contextMenu = null
        nameDialog = null
        return changed
    }

    private fun rename(dialog: ProjectNameDialog): HollowIdeFileOperationResult {
        val oldPath = dialog.path
        val parent = oldPath.substringBeforeLast('/', "")
        val newName = dialog.name.trim()
        val newPath = if (parent.isBlank()) newName else "$parent/$newName"
        val result = model.rename(oldPath, dialog.name)
        if (result == HollowIdeFileOperationResult.Success) {
            closeDockItem(fileDockItemId(oldPath))
            model.files[newPath]?.let(openFile)
            HollowNotifications.undo(
                title = Lang.Hollowengine.Gui.Ide.File.RENAMED.lang.format(newName),
                label = Lang.Hollowengine.Gui.Notification.UNDO.lang,
            ) { rename(newPath, oldPath.substringAfterLast('/')) }
        }
        return result
    }

    private fun rename(path: String, name: String) {
        val result = model.rename(path, name)
        result.notifyFailure()
    }

    private fun openNameDialog(
        action: ProjectNameAction,
        path: String,
        template: HollowIdeScriptTemplate? = null,
        creation: IdeFileCreation? = null,
    ) {
        val defaultName = when (action) {
            ProjectNameAction.Rename -> path.substringAfterLast('/')
            ProjectNameAction.CreateFile -> creation?.suggestedName ?: template?.suggestedFileName ?: "new_file.txt"
            ProjectNameAction.CreateFolder -> "new_folder"
        }
        val menu = contextMenu
        contextMenu = null
        nameDialog = ProjectNameDialog(
            action = action,
            path = path,
            name = defaultName,
            x = menu?.x ?: pointerX(),
            y = menu?.y ?: pointerY(),
            template = template,
            isDirectory = path.fromReadablePath().isDirectory,
            fileCreation = creation,
        )
    }

    private fun canCreateSoundEvents(node: HollowIdeFileNode): Boolean {
        if (!node.isDirectory || !NamespaceFolderRegex.matches(node.path)) return false
        return !"${node.path}/sounds.json".fromReadablePath().exists()
    }

    private fun isDoubleClick(path: String): Boolean {
        val now = System.currentTimeMillis()
        val doubleClick = lastClickPath == path && now - lastClickAtMillis <= ProjectTreeDoubleClickMillis
        rememberClick(path, now)
        return doubleClick
    }

    private fun rememberClick(path: String, now: Long = System.currentTimeMillis()) {
        lastClickPath = path
        lastClickAtMillis = now
    }
}

internal class IdeFileCreation(
    val title: String,
    val suggestedName: String,
    val extension: String,
    val content: (String) -> ByteArray,
)

internal enum class ProjectShortcut {
    Copy, Cut, Paste, Delete, Rename, CreateFolder, CreateFile,
}

internal fun resolveProjectShortcut(
    key: Int,
    modifiers: Int,
    hasSelectedPath: Boolean,
): ProjectShortcut? {
    return when {
        HollowKeys.COPY.matches(key, modifiers) && hasSelectedPath -> ProjectShortcut.Copy
        HollowKeys.CUT.matches(key, modifiers) && hasSelectedPath -> ProjectShortcut.Cut
        HollowKeys.PASTE.matches(key, modifiers) -> ProjectShortcut.Paste
        HollowKeys.DELETE.matches(key, modifiers) && hasSelectedPath -> ProjectShortcut.Delete
        HollowKeys.RENAME.matches(key, modifiers) && hasSelectedPath -> ProjectShortcut.Rename
        HollowKeys.NEW_FOLDER.matches(key, modifiers) -> ProjectShortcut.CreateFolder
        HollowKeys.NEW_FILE.matches(key, modifiers) -> ProjectShortcut.CreateFile
        else -> null
    }
}

private const val ProjectTreeDoubleClickMillis = 350L

/** Resource-namespace folders like `assets/<modid>` where a `sounds.json` belongs. */
private val NamespaceFolderRegex = Regex("^assets/[^/]+$")
