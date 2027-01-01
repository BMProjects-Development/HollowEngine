package ru.hollowhorizon.hollowengine.client.ui.ide.remote

import androidx.compose.runtime.*
import net.minecraft.client.Minecraft
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.addons.project.remote.*

internal class RemoteProjectPanelController(
    private val workspace: RemoteProjectWorkspace,
    private val focus: () -> Unit,
    private val pointer: () -> Pair<Float, Float>,
) {
    private var context by mutableStateOf<Pair<RemoteProjectWorkspace.Node, UiRect>?>(null)
    private var dialog by mutableStateOf<ProjectNameDialog?>(null)
    private var deletePath by mutableStateOf<String?>(null)
    private var cutPath by mutableStateOf<String?>(null)
    private var lastPath: String? = null
    private var lastClick = 0L
    private var clipboardSession = 0L

    fun closePopups(): Boolean {
        val open = context != null || dialog != null || deletePath != null
        context = null
        dialog = null
        deletePath = null
        return open
    }

    fun click(node: RemoteProjectWorkspace.Node, event: UiEvent, enter: (() -> Unit)? = null) {
        focus()
        workspace.selectedPath = node.path
        if (event.button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            context = node to UiRect(event.x, event.y, 0f, 0f)
            lastPath = null
            return
        }
        context = null
        val now = System.nanoTime()
        if (lastPath == node.path && now - lastClick < 400_000_000) {
            lastPath = null
            if (!node.directory) workspace.open(node.path) else if (enter != null) enter() else workspace.toggle(node.path)
        } else {
            lastPath = node.path
            lastClick = now
        }
    }

    fun shortcut(key: Int, modifiers: Int, shortcutsActive: Boolean): Boolean {
        if (!workspace.selected) return false
        if (key == GLFW.GLFW_KEY_ESCAPE && closePopups()) return true
        if (dialog != null && key in listOf(GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER)) {
            submit()
            return true
        }
        if (!shortcutsActive || dialog != null || deletePath != null) return false
        if (key == GLFW.GLFW_KEY_F5) {
            workspace.refresh()
            return true
        }
        val node = workspace.tree("").firstOrNull { it.path == workspace.selectedPath } ?: return false
        if (HollowKeys.COPY.matches(key, modifiers)) {
            copyPath(node.path)
            return true
        }
        return when (resolveProjectShortcut(key, modifiers, node.depth > 1)) {
            ProjectShortcut.CreateFile -> true.also { if (node.depth > 0) name(node, ProjectNameAction.CreateFile) }
            ProjectShortcut.CreateFolder -> true.also { name(node, ProjectNameAction.CreateFolder) }
            ProjectShortcut.Rename -> true.also { name(node, ProjectNameAction.Rename) }
            ProjectShortcut.Delete -> true.also { deletePath = node.path }
            ProjectShortcut.Cut -> true.also { cut(node.path) }
            ProjectShortcut.Paste -> true.also { paste(node) }
            ProjectShortcut.Copy, null -> false
        }
    }

    fun drag(node: RemoteProjectWorkspace.Node, icon: String?): UiDragItem? =
        node.takeIf { it.depth > 1 }?.let { UiDragItem(DraggedPath(node.path), icon, node.label) }

    fun accepts(node: RemoteProjectWorkspace.Node, drag: UiDragItem): Boolean =
        (drag.payload as? DraggedPath)?.let { canMove(it.path, node) } == true

    fun drop(node: RemoteProjectWorkspace.Node, drag: UiDragItem): Boolean {
        if (!accepts(node, drag)) return false
        moveInto((drag.payload as DraggedPath).path, node.path)
        return true
    }

    fun dismissMenu() {
        context = null
    }

    @Composable
    fun Menus() {
        context?.let { (node, anchor) ->
            ExplorerContextMenu(anchor, ::dismissMenu) {
                if (node.depth > 0) action("$RemoteLang.new_file".lang) { name(node, ProjectNameAction.CreateFile) }
                action("$RemoteLang.new_folder".lang) { name(node, ProjectNameAction.CreateFolder) }
                if (node.depth > 0 && cutPath != null && clipboardSession == RemoteProjectConnection.session) {
                    action("$RemoteLang.move_here".lang) { paste(node) }
                }
                section {
                    if (node.depth > 1) {
                        action("$RemoteLang.rename".lang) { name(node, ProjectNameAction.Rename) }
                        action("$RemoteLang.cut".lang) { cut(node.path) }
                        action("$RemoteLang.delete".lang) { deletePath = node.path }
                    }
                    if (node.depth > 0) action("hollowengine.gui.ide.project.copy_path".lang) { copyPath(node.path) }
                }
                action("$RemoteLang.refresh".lang) { workspace.refresh() }
            }
        }
        HollowIdeProjectNameDialog(
            dialog = dialog,
            onNameChange = { dialog = dialog?.copy(name = it) },
            onConfirm = ::submit,
            onCancel = { dialog = null },
            title = dialog?.action?.let { "$RemoteLang.${it.labelKey}".lang },
            confirmLabel = "$RemoteLang.confirm".lang,
            cancelLabel = "$RemoteLang.cancel".lang,
        )
        deletePath?.let { path ->
            val (x, y) = pointer()
            val anchor = remember(path) { UiRect(x, y, 0f, 0f) }
            ContextMenu(
                id = "remote-project-delete",
                anchorBounds = anchor,
                items = listOf(
                    UiDropdownItem("$RemoteLang.confirm_delete".lang(path)) {
                        workspace.mutate(RemoteProjectCommand.Delete(path))
                    },
                    UiDropdownItem("$RemoteLang.cancel".lang),
                ),
                onExpandedChange = { if (!it) deletePath = null },
            )
        }
    }

    private fun name(node: RemoteProjectWorkspace.Node, action: ProjectNameAction) {
        val (x, y) = pointer()
        val path = if (action == ProjectNameAction.Rename) node.path else node.parent
        val initial = if (action == ProjectNameAction.Rename) node.label else ""
        dialog = ProjectNameDialog(action, path, initial, x, y, isDirectory = node.directory)
    }

    private fun submit() {
        val form = dialog ?: return
        val name = form.name.trim()
        if (name.isEmpty() || name.any { it == '/' || it == '\\' }) {
            notifyRemoteProjectError(RemoteProjectError.INVALID_PATH)
            return
        }
        val command = when (form.action) {
            ProjectNameAction.CreateFile -> RemoteProjectCommand.Create(joinProjectPath(form.path, name), false)
            ProjectNameAction.CreateFolder -> RemoteProjectCommand.Create(joinProjectPath(form.path, name), true)
            ProjectNameAction.Rename -> RemoteProjectCommand.Move(
                form.path,
                joinProjectPath(projectPathParent(form.path), name)
            )
        }
        workspace.mutate(command) {
            if (dialog == form) dialog = null
            if (command is RemoteProjectCommand.Create) {
                workspace.expand(form.path)
                if (!command.directory) workspace.open(command.path)
            }
        }
    }

    private fun cut(path: String) {
        clipboardSession = RemoteProjectConnection.session
        cutPath = path
    }

    private fun copyPath(path: String) {
        Minecraft.getInstance().keyboardHandler.clipboard = path
    }

    private fun paste(node: RemoteProjectWorkspace.Node) {
        val path = cutPath?.takeIf { clipboardSession == RemoteProjectConnection.session } ?: return
        moveInto(path, node.parent) { if (cutPath == path) cutPath = null }
    }

    private fun moveInto(path: String, directory: String, completed: () -> Unit = {}) {
        val target = joinProjectPath(directory, path.substringAfterLast('/'))
        workspace.mutate(RemoteProjectCommand.Move(path, target)) {
            workspace.expand(directory)
            completed()
        }
    }

    private fun canMove(path: String, target: RemoteProjectWorkspace.Node): Boolean =
        target.directory && target.depth > 0 && !projectPathContains(
            path,
            target.path
        ) && projectPathParent(path) != target.path

    private data class DraggedPath(val path: String)
}

internal fun ExplorerMenuBuilder.projectSources(
    workspace: RemoteProjectWorkspace,
    unlock: () -> Unit,
    switch: (Boolean) -> Unit,
) {
    val access = RemoteProjectConnection.access
    if (access == RemoteProjectAccess.UNAVAILABLE) return
    section {
        choice("$RemoteLang.local".lang, !workspace.selected) { switch(false) }
        val label = if (access == RemoteProjectAccess.LOCKED) "unlock" else "server"
        choice("$RemoteLang.$label".lang, workspace.selected) {
            if (access == RemoteProjectAccess.LOCKED) unlock() else switch(true)
        }
    }
}

@Composable
internal fun RemoteProjectEditorStatus(file: HollowIdeOpenFile, workspace: RemoteProjectWorkspace) {
    val remote = file.remote ?: return
    val message = when {
        !remote.online -> RemoteProjectError.DISCONNECTED.message()
        remote.missing -> RemoteProjectError.MISSING.message()
        remote.conflict != null -> RemoteProjectError.CONFLICT.message()
        else -> remote.error?.message()
    } ?: return
    Row(
        tags = listOf("ide-remote-status"),
        modifier = Modifier.size(100.percent, 26.px).alignItems(vertical = UiAlign.CENTER),
    ) {
        Text(message, tags = listOf("ide-remote-message"))
        if (remote.conflict != null && remote.online && !remote.saving) {
            var expanded by remember { mutableStateOf(false) }
            UiDropdown(
                id = "ide-remote-conflict-${file.id}",
                label = "$RemoteLang.resolve".lang,
                expanded = expanded,
                onExpandedChange = { expanded = it },
                items = buildList {
                    if (file.textOrNull != null) add(UiDropdownItem("$RemoteLang.view_server".lang) { workspace.showServerVersion(file) })
                    add(UiDropdownItem("$RemoteLang.use_server".lang) { remote.useServerVersion(file) })
                    add(UiDropdownItem("$RemoteLang.keep_local".lang) { remote.useLatestRevision() })
                },
            )
        }
    }
}

internal const val RemoteLang = "hollowengine.gui.ide.remote"

private val ProjectNameAction.labelKey: String
    get() = when (this) {
        ProjectNameAction.CreateFile -> "new_file"
        ProjectNameAction.CreateFolder -> "new_folder"
        ProjectNameAction.Rename -> "rename"
    }
