package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.*
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.notification.HollowNotifications
import ru.hollowhorizon.hollowengine.client.ui.widgets.TextFieldState
import ru.hollowhorizon.hollowengine.client.utils.IconHelper
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.generated.Lang


@Composable
internal fun HollowIdeProjectContextMenu(
    project: HollowIdeProjectController,
    contributedActions: (ProjectContextMenu) -> List<HollowIdeProjectActionEntry>,
    navigation: ExplorerMenuBuilder.() -> Unit,
) {
    val menu = project.contextMenu ?: return
    val path = menu.path
    val contributed = contributedActions(menu)
    ExplorerContextMenu(UiRect(menu.x, menu.y, 0f, 0f), project::dismissMenu) {
        section(navigation)
        if (menu.isVirtual) {
            section { contributed.forEach(::contribution) }
        } else {
            submenu(Lang.Hollowengine.Gui.Ide.Project.Menu.CREATE.lang, ProjectMenuIcons.NEW_FILE) {
                action(Lang.Hollowengine.Gui.Ide.Project.Menu.FILE.lang, ProjectMenuIcons.NEW_FILE, "Alt+Insert") { project.openCreateFileDialog(path) }
                action(Lang.Hollowengine.Gui.Ide.Project.Menu.FOLDER.lang, ProjectMenuIcons.NEW_FOLDER, "Alt+Shift+Insert") { project.openCreateFolderDialog(path) }
                if (menu.canCreateScripts) section {
                    submenu(Lang.Hollowengine.Gui.Ide.Project.Menu.SCRIPT.lang, IconHelper.forFile("script.kts").toString()) {
                        scriptTemplates().forEach { template ->
                            action(template.label, template.icon, template.extension) { project.openCreateScriptDialog(path, template) }
                        }
                    }
                }
                section {
                    if (menu.canCreateSoundEvents) {
                        action(Lang.Hollowengine.Gui.Ide.Project.Menu.SOUND_EVENTS.lang, IconHelper.forFile("sounds.ogg").toString()) {
                            project.createSoundEvents(path)
                        }
                    }
                    contributed.filter { it.section == HollowIdeProjectActionSection.CREATE }.forEach(::contribution)
                }
            }
        }
        section {
            if (!menu.isVirtual && path.isNotEmpty()) {
                action(Lang.Hollowengine.Gui.Ide.Project.Menu.RENAME.lang, ProjectMenuIcons.RENAME, HollowKeys.RENAME.shortcut) { project.openRenameDialog(path) }
                action(Lang.Hollowengine.Gui.Ide.Project.Menu.COPY.lang, ProjectMenuIcons.COPY, HollowKeys.COPY.shortcut) { project.copy(path, false) }
            }
            action(Lang.Hollowengine.Gui.Ide.Project.COPY_PATH.lang, ProjectMenuIcons.COPY) { project.copyPath(path) }
            if (!menu.isVirtual) {
                if (path.isNotEmpty()) action(Lang.Hollowengine.Gui.Ide.Project.Menu.CUT.lang, ProjectMenuIcons.CUT, HollowKeys.CUT.shortcut) {
                    project.copy(path, true)
                }
                action(Lang.Hollowengine.Gui.Ide.Project.Menu.PASTE.lang, ProjectMenuIcons.PASTE, HollowKeys.PASTE.shortcut) { project.pasteInto(path) }
            }
        }
        if (!menu.isVirtual) {
            section {
                action(Lang.Hollowengine.Gui.Ide.Project.SHOW_IN_EXPLORER.lang, ProjectMenuIcons.REVEAL) { project.showInExplorer(path) }
                if (path.isNotEmpty()) action(Lang.Hollowengine.Gui.Ide.Project.Menu.DELETE.lang, ProjectMenuIcons.DELETE, HollowKeys.DELETE.shortcut) {
                    project.delete(path)
                }
            }
            section { contributed.filter { it.section == HollowIdeProjectActionSection.GENERAL }.forEach(::contribution) }
        }
    }
}

internal const val ProjectNameDialogInputId = "project-name-dialog-input"

@Composable
internal fun HollowIdeProjectNameDialog(
    dialog: ProjectNameDialog?,
    onNameChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    title: String? = null,
    confirmLabel: String = "OK",
    cancelLabel: String = "Cancel",
) {
    if (dialog == null) return
    val fieldState = remember(dialog.action, dialog.path, dialog.template, dialog.fileCreation) {
        TextFieldState(initialText = dialog.name).apply {
            val isFolderName = dialog.action == ProjectNameAction.CreateFolder ||
                (dialog.action == ProjectNameAction.Rename && dialog.isDirectory)
            val templateExt = dialog.template?.extension?.takeIf { dialog.name.endsWith(it, ignoreCase = true) }
            val selectionEnd = when {
                isFolderName -> dialog.name.length
                templateExt != null -> (dialog.name.length - templateExt.length).coerceAtLeast(0)
                else -> dialog.name.lastIndexOf('.').takeIf { it > 0 } ?: dialog.name.length
            }
            setSelection(0, selectionEnd)
        }
    }
    Popup(
        anchorBounds = UiRect(dialog.x, dialog.y, 0f, 0f),
        alignment = UiPopupAlignment.Cursor,
        id = "project-name-dialog",
        tags = listOf("dropdown-popup", "project-name-dialog"),
        modal = true,
    ) {
        val focus = LocalUiFocusRequester.current
        LaunchedEffect(Unit) { focus.request(ProjectNameDialogInputId) }
        Text(title ?: dialog.title, tags = listOf("project-name-dialog-title"))
        TextField(
            value = dialog.name,
            onChange = onNameChange,
            state = fieldState,
            id = ProjectNameDialogInputId,
            tags = listOf("project-name-dialog-input"),
            modifier = Modifier.size(180.px, 24.px).onKeyInput { input ->
                when (input.key) {
                    GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                        onConfirm()
                        input.consume()
                    }

                    GLFW.GLFW_KEY_ESCAPE -> {
                        onCancel()
                        input.consume()
                    }
                }
            },
        )
        Row(tags = listOf("project-name-dialog-actions")) {
            DialogActionItem(confirmLabel, onConfirm)
            DialogActionItem(cancelLabel, onCancel)
        }
    }
}

@Composable
private fun DialogActionItem(label: String, action: () -> Unit) {
    Row(
        tags = listOf("dropdown-item", "project-context-menu-item"),
        modifier = Modifier.input(hoverable = true, clickable = true).cursor(UiCursorShape.HAND)
            .alignItems(vertical = UiAlign.CENTER).onClick { event ->
                action()
                event.consume()
            },
    ) {
        Text(label, tags = listOf("dropdown-item-label", "project-context-menu-label"))
    }
}

internal data class ProjectContextMenu(
    val path: String,
    val x: Float,
    val y: Float,
    val canCreateScripts: Boolean = false,
    val canCreateSoundEvents: Boolean = false,
    val isVirtual: Boolean = false,
)

internal data class ProjectNameDialog(
    val action: ProjectNameAction,
    val path: String,
    val name: String,
    val x: Float,
    val y: Float,
    val template: HollowIdeScriptTemplate? = null,
    val isDirectory: Boolean = false,
    val fileCreation: IdeFileCreation? = null,
) {
    val title: String
        get() = when (action) {
            ProjectNameAction.CreateFile -> fileCreation?.title ?: template?.label ?: Lang.Hollowengine.Gui.Ide.Project.Menu.FILE.lang
            ProjectNameAction.CreateFolder -> Lang.Hollowengine.Gui.Ide.Project.Menu.FOLDER.lang
            ProjectNameAction.Rename -> Lang.Hollowengine.Gui.Ide.Project.Menu.RENAME.lang
        }
}

internal enum class ProjectNameAction {
    CreateFile, CreateFolder, Rename,
}

internal fun HollowIdeFileOperationResult.failureMessage(): String? {
    return when (this) {
        HollowIdeFileOperationResult.Success -> null
        HollowIdeFileOperationResult.InvalidName -> Lang.Hollowengine.Gui.Ide.File.INVALID_NAME.lang
        HollowIdeFileOperationResult.AlreadyExists -> Lang.Hollowengine.Gui.Ide.File.ALREADY_EXISTS.lang
        HollowIdeFileOperationResult.NotFound -> Lang.Hollowengine.Gui.Ide.File.NOT_FOUND.lang
    }
}

internal fun HollowIdeFileOperationResult.notifyFailure() {
    failureMessage()?.let { HollowNotifications.error(it) }
}

/** The icons of the project menu, drawn in the family of the rest of the IDE. */
internal object ProjectMenuIcons {
    private const val ROOT = "hollowengine:textures/gui/icons/actions/"

    const val NEW_FILE = ROOT + "new_file.svg"
    const val NEW_FOLDER = ROOT + "new_folder.svg"
    const val RENAME = ROOT + "rename.svg"
    const val COPY = ROOT + "copy.svg"
    const val CUT = ROOT + "cut.svg"
    const val PASTE = ROOT + "paste.svg"
    const val REVEAL = ROOT + "reveal.svg"
    const val DELETE = ROOT + "delete.svg"
}
