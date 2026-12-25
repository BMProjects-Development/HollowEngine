package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.*
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.notification.HollowNotifications
import ru.hollowhorizon.hollowengine.client.ui.widgets.ContextMenu
import ru.hollowhorizon.hollowengine.client.ui.widgets.TextFieldState
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.utils.IconHelper
import ru.hollowhorizon.hollowengine.client.utils.lang

private const val MENU_LANG = "hollowengine.gui.ide.project.menu"

@Composable
internal fun HollowIdeProjectContextMenu(
    menu: ProjectContextMenu?,
    onCreateFile: (String) -> Unit,
    onCreateFolder: (String) -> Unit,
    onCreateScript: (String, HollowIdeScriptTemplate) -> Unit,
    onCreateSoundEvents: (String) -> Unit,
    onRename: (String) -> Unit,
    onCopy: (String) -> Unit,
    onCopyPath: (String) -> Unit,
    onCut: (String) -> Unit,
    onPaste: (String) -> Unit,
    onShowInExplorer: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
    contributedActions: (ProjectContextMenu) -> List<HollowIdeProjectActionEntry> = { emptyList() },
) {
    if (menu == null) return
    val contributed = contributedActions(menu)
    val items = if (menu.isVirtual) {
        buildList {
            contributed.forEach { add(it.toDropdownItem()) }
            add(
                UiDropdownItem(
                    label = "hollowengine.gui.ide.project.copy_path".lang,
                    mark = UiMenuParts.icon(ProjectMenuIcons.COPY),
                    separatorBefore = isNotEmpty(),
                ) { onCopyPath(menu.path) },
            )
        }
    } else {
        val createContributions = contributed.filter { it.section == HollowIdeProjectActionSection.CREATE }
        val generalContributions = contributed.filter { it.section == HollowIdeProjectActionSection.GENERAL }
        val createItems = buildList {
            add(
                UiDropdownItem(
                    label = "$MENU_LANG.file".lang,
                    mark = UiMenuParts.icon(ProjectMenuIcons.NEW_FILE),
                    tail = UiMenuParts.shortcut("Alt+Insert"),
                ) { onCreateFile(menu.path) },
            )
            add(
                UiDropdownItem(
                    label = "$MENU_LANG.folder".lang,
                    mark = UiMenuParts.icon(ProjectMenuIcons.NEW_FOLDER),
                    tail = UiMenuParts.shortcut("Alt+Shift+Insert"),
                ) { onCreateFolder(menu.path) },
            )
            if (menu.canCreateScripts) {
                add(
                    UiDropdownItem(
                        label = "$MENU_LANG.script".lang,
                        mark = UiMenuParts.icon(IconHelper.forFile("script.kts").toString()),
                        separatorBefore = true,
                        children = scriptTemplates().map { template ->
                            UiDropdownItem(
                                label = template.label,
                                mark = UiMenuParts.icon(template.icon),
                                tail = UiMenuParts.shortcut(template.extension),
                            ) { onCreateScript(menu.path, template) }
                        },
                    ),
                )
            }
            val assetItems = buildList {
                if (menu.canCreateSoundEvents) {
                    add(
                        UiDropdownItem(
                            label = "$MENU_LANG.sound_events".lang,
                            mark = UiMenuParts.icon(IconHelper.forFile("sounds.ogg").toString()),
                        ) { onCreateSoundEvents(menu.path) },
                    )
                }
                createContributions.forEach { add(it.toDropdownItem()) }
            }
            assetItems.forEachIndexed { index, item ->
                add(if (index == 0) item.copy(separatorBefore = true) else item)
            }
        }
        buildList {
            add(
                UiDropdownItem(
                    label = "$MENU_LANG.create".lang,
                    mark = UiMenuParts.icon(ProjectMenuIcons.NEW_FILE),
                    children = createItems,
                ),
            )
            add(
                UiDropdownItem(
                    label = "$MENU_LANG.rename".lang,
                    mark = UiMenuParts.icon(ProjectMenuIcons.RENAME),
                    tail = UiMenuParts.shortcut(HollowKeys.RENAME.shortcut),
                    separatorBefore = true,
                ) { onRename(menu.path) },
            )
            add(
                UiDropdownItem(
                    label = "$MENU_LANG.copy".lang,
                    mark = UiMenuParts.icon(ProjectMenuIcons.COPY),
                    tail = UiMenuParts.shortcut(HollowKeys.COPY.shortcut),
                ) { onCopy(menu.path) },
            )
            add(
                UiDropdownItem(
                    label = "hollowengine.gui.ide.project.copy_path".lang,
                    mark = UiMenuParts.icon(ProjectMenuIcons.COPY),
                ) { onCopyPath(menu.path) },
            )
            add(
                UiDropdownItem(
                    label = "$MENU_LANG.cut".lang,
                    mark = UiMenuParts.icon(ProjectMenuIcons.CUT),
                    tail = UiMenuParts.shortcut(HollowKeys.CUT.shortcut),
                ) { onCut(menu.path) },
            )
            add(
                UiDropdownItem(
                    label = "$MENU_LANG.paste".lang,
                    mark = UiMenuParts.icon(ProjectMenuIcons.PASTE),
                    tail = UiMenuParts.shortcut(HollowKeys.PASTE.shortcut),
                ) { onPaste(menu.path) },
            )
            add(
                UiDropdownItem(
                    label = "hollowengine.gui.ide.project.show_in_explorer".lang,
                    mark = UiMenuParts.icon(ProjectMenuIcons.REVEAL),
                    separatorBefore = true,
                ) { onShowInExplorer(menu.path) },
            )
            add(
                UiDropdownItem(
                    label = "$MENU_LANG.delete".lang,
                    mark = UiMenuParts.icon(ProjectMenuIcons.DELETE),
                    tail = UiMenuParts.shortcut(HollowKeys.DELETE.shortcut),
                ) { onDelete(menu.path) },
            )
            generalContributions.forEachIndexed { index, entry ->
                val item = entry.toDropdownItem()
                add(if (index == 0) item.copy(separatorBefore = true) else item)
            }
        }
    }

    ContextMenu(
        id = "project-context-menu",
        anchorBounds = UiRect(menu.x, menu.y, 0f, 0f),
        items = items,
        alignment = UiPopupAlignment.Cursor,
        onExpandedChange = { expanded -> if (!expanded) onDismiss() },
    )
}

private fun HollowIdeProjectActionEntry.toDropdownItem(): UiDropdownItem = UiDropdownItem(
    label = label,
    mark = UiMenuParts.icon(icon),
    children = children.takeIf { it.isNotEmpty() }?.map { it.toDropdownItem() },
    onClick = run,
)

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
            ProjectNameAction.CreateFile -> fileCreation?.title ?: template?.label ?: "$MENU_LANG.file".lang
            ProjectNameAction.CreateFolder -> "$MENU_LANG.folder".lang
            ProjectNameAction.Rename -> "$MENU_LANG.rename".lang
        }
}

internal enum class ProjectNameAction {
    CreateFile, CreateFolder, Rename,
}

internal fun HollowIdeFileOperationResult.failureMessage(): String? {
    return when (this) {
        HollowIdeFileOperationResult.Success -> null
        HollowIdeFileOperationResult.InvalidName -> "hollowengine.gui.ide.file.invalid_name".lang
        HollowIdeFileOperationResult.AlreadyExists -> "hollowengine.gui.ide.file.already_exists".lang
        HollowIdeFileOperationResult.NotFound -> "hollowengine.gui.ide.file.not_found".lang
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
