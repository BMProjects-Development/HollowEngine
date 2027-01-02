package ru.hollowhorizon.hollowengine.client.ui.ide

import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeyAction
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.generated.Assets

/**
 * Command of a file's context menu. [keyAction] is the keymap action that does the same, whose chord the menu shows
 * as it is bound now; [shortcut] is fixed text for an action the keymap does not know.
 */
class HollowIdeFileAction(
    val id: String,
    val label: String,
    val shortcut: String = "",
    val icon: String? = null,
    val separatorBefore: Boolean = false,
    val isVisible: (HollowIdeFileActionContext) -> Boolean = { true },
    val isEnabled: (HollowIdeFileActionContext) -> Boolean = { true },
    val keyAction: HollowKeyAction? = null,
    val run: (HollowIdeFileActionContext) -> Unit,
) {
    init {
        require(id.isNotBlank()) { "File action ID cannot be blank" }
    }

    val shortcutText: String get() = keyAction?.let { it.shortcut.orEmpty() } ?: shortcut
}

interface HollowIdeFileActionContext {
    val file: HollowIdeOpenFile

    val canFormat: Boolean

    fun save(): Boolean
    fun close()
    fun closeOthers()
    fun closeAll()
    fun reformat()
    fun revealInProjectView()
    fun showInExplorer()
    fun copyPath()
    fun setStatus(message: String)
}

/** The actions every editor tab offers, in the order the menu shows them. */
object HollowIdeStandardFileActions {
    const val SaveId = "save"
    const val ReformatId = "reformat"
    const val CloseId = "close"
    const val CloseOthersId = "close-others"
    const val CloseAllId = "close-all"
    const val CopyPathId = "copy-path"
    const val RevealId = "reveal"
    const val ShowInExplorerId = "show-in-explorer"

    val actions: List<HollowIdeFileAction> = listOf(
        HollowIdeFileAction(
            id = SaveId,
            label = "Save",
            keyAction = HollowKeys.SAVE,
            icon = SaveIcon,
            isVisible = { !it.file.readOnly },
            isEnabled = { it.file.hasUnsavedChanges },
            run = { it.save() },
        ),
        HollowIdeFileAction(
            id = ReformatId,
            label = "Reformat Code",
            keyAction = HollowKeys.FORMAT,
            icon = ReformatIcon,
            isVisible = { it.canFormat },
            run = { it.reformat() },
        ),
        HollowIdeFileAction(
            id = CloseId,
            label = "Close",
            keyAction = HollowKeys.CLOSE_TAB,
            icon = CloseIcon,
            separatorBefore = true,
            run = { it.close() },
        ),
        HollowIdeFileAction(
            id = CloseOthersId,
            label = "Close Others",
            run = { it.closeOthers() },
        ),
        HollowIdeFileAction(
            id = CloseAllId,
            label = "Close All",
            run = { it.closeAll() },
        ),
        HollowIdeFileAction(
            id = CopyPathId,
            label = "Copy Path",
            icon = CopyIcon,
            separatorBefore = true,
            run = { it.copyPath() },
        ),
        HollowIdeFileAction(
            id = RevealId,
            label = "Select in Project View",
            icon = ProjectIcon,
            isVisible = { !it.file.virtual },
            run = { it.revealInProjectView() },
        ),
        HollowIdeFileAction(
            id = ShowInExplorerId,
            label = "Show in Explorer",
            icon = FolderIcon,
            isVisible = { !it.file.virtual },
            run = { it.showInExplorer() },
        ),
    )
}

internal fun fileContextMenuActions(context: HollowIdeFileActionContext): List<HollowIdeFileAction> {
    val declared = context.file.type.actions + HollowIdeExtensionPoints.FILE_ACTIONS.registrations.flatMap { extension ->
        runCatching { extension.invoke { provider -> provider.actions(context) } }
            .onFailure { failure ->
                HollowEngine.LOGGER.error(
                    "IDE file action extension '{}' failed for '{}'",
                    extension.qualifiedId,
                    context.file.path,
                    failure,
                )
            }
            .getOrDefault(emptyList())
    }
    if (declared.isEmpty()) return HollowIdeStandardFileActions.actions.filter { it.isVisible(context) }

    val overrides = declared.associateBy(HollowIdeFileAction::id)
    val standard = HollowIdeStandardFileActions.actions.map { overrides[it.id] ?: it }
    val standardIds = HollowIdeStandardFileActions.actions.mapTo(HashSet()) { it.id }
    val added = declared.filterNot { it.id in standardIds }
    val visible = (standard + added).filter { it.isVisible(context) }

    val firstAdded = visible.indexOfFirst { action -> added.any { it.id == action.id } }
    if (firstAdded < 0) return visible
    return visible.mapIndexed { index, action ->
        if (index != firstAdded || action.separatorBefore) action else action.withSeparator()
    }
}

private fun HollowIdeFileAction.withSeparator() = HollowIdeFileAction(
    id = id,
    label = label,
    shortcut = shortcut,
    icon = icon,
    separatorBefore = true,
    isVisible = isVisible,
    isEnabled = isEnabled,
    keyAction = keyAction,
    run = run,
)

private const val SaveIcon = Assets.Hollowengine.Textures.Gui.Icons.SAVE_ID
private const val ReformatIcon = Assets.Hollowengine.Textures.Gui.Icons.CODE_EDITOR_ID
private const val CloseIcon = Assets.Hollowengine.Textures.Gui.Icons.CROSS_ID
private const val CopyIcon = Assets.Hollowengine.Textures.Gui.Icons.COPY_ID
private const val FolderIcon = Assets.Hollowengine.Textures.Gui.Icons.FOLDER_OPEN_ID
