package ru.hollowhorizon.hollowengine.client.ui.ide

import ru.hollowhorizon.hollowengine.client.editor.EditorMode
import ru.hollowhorizon.hollowengine.client.editor.GizmoEditMode
import ru.hollowhorizon.hollowengine.client.editor.TransformGizmoEditor
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.render.lighting.ClusterDebug
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLights
import ru.hollowhorizon.hollowengine.client.ui.docking.DockLang
import ru.hollowhorizon.hollowengine.client.ui.docking.DockingState
import ru.hollowhorizon.hollowengine.client.ui.docking.isOnScreen
import ru.hollowhorizon.hollowengine.client.ui.docking.toggleOnScreen
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownSlider
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.addons.ClientResources
import ru.hollowhorizon.hollowengine.common.config.HollowEngineConfig
import ru.hollowhorizon.hollowengine.common.config.LocalShadowQuality
import ru.hollowhorizon.hollowengine.common.config.VolumeQuality
import ru.hollowhorizon.hollowengine.common.config.ScreenReflectionQuality
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.network.ReloadServerResourcesPacket
import ru.hollowhorizon.hollowengine.common.utils.DesktopUtil
import ru.hollowhorizon.hollowengine.common.utils.isProduction
import ru.hollowhorizon.hollowengine.common.utils.openUrl
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

internal const val MenuLang = "hollowengine.gui.ide.menu"
private const val DocsUrl = "https://0mods.team/docs/hollowengine"
private const val RepositoryUrl = "https://github.com/HollowHorizon/HollowEngine"

internal fun hollowIdeFileMenuItems(
    model: HollowIdeModel,
    dock: DockingState,
    packaging: HollowIdeProjectPackaging,
    focusedFile: () -> HollowIdeOpenFile?,
    canReformat: (HollowIdeOpenFile) -> Boolean,
    onReformat: (HollowIdeOpenFile) -> Unit,
    onSearch: () -> Unit,
    operator: Boolean,
): List<UiDropdownItem> {
    val focused = focusedFile()
    return listOfNotNull(
        UiDropdownItem(Lang.Hollowengine.Gui.Ide.Menu.SEARCH.lang, mark = UiMenuParts.icon(SearchIcon), tail = UiMenuParts.shortcut(HollowKeys.SEARCH.shortcut), onClick = onSearch),
        UiDropdownItem(Lang.Hollowengine.Gui.Ide.Menu.SAVE.lang, mark = UiMenuParts.icon(Assets.Hollowengine.Textures.Gui.Icons.SAVE_ID), enabled = focused != null, tail = UiMenuParts.shortcut(HollowKeys.SAVE.shortcut), separatorBefore = true) {
            focused?.let { file ->
                model.save(file.path)
                dock.updateItem(file.dockItem())
            }
        },
        UiDropdownItem(Lang.Hollowengine.Gui.Ide.Menu.SAVE_ALL.lang, mark = UiMenuParts.icon(Assets.Hollowengine.Textures.Gui.Icons.SAVE_ALL_ID), enabled = model.files.values.any { it.dirty }) {
            model.saveAll()
            model.files.values.forEach { dock.updateItem(it.dockItem()) }
        },
        UiDropdownItem(
            label = Lang.Hollowengine.Gui.Ide.Menu.REFORMAT.lang,
            mark = UiMenuParts.icon(Assets.Hollowengine.Textures.Gui.Icons.CODE_EDITOR_ID),
            enabled = focused != null && canReformat(focused),
            tail = UiMenuParts.shortcut(HollowKeys.FORMAT.shortcut),
        ) {
            focused?.let(onReformat)
        },
        UiDropdownItem(Lang.Hollowengine.Gui.Ide.Project.SETTINGS.lang, mark = UiMenuParts.icon(OptionsIcon), separatorBefore = true) {
            packaging.openSettings()
        },
        UiDropdownItem(Lang.Hollowengine.Gui.Ide.Project.IMPORT.lang, mark = UiMenuParts.icon(Assets.Hollowengine.Textures.Gui.Icons.LOAD_ID)) { packaging.startImport() },
        UiDropdownItem(Lang.Hollowengine.Gui.Ide.Project.EXPORT.lang, mark = UiMenuParts.icon(Assets.Hollowengine.Textures.Gui.Icons.EXPORT_ID)) { packaging.openExport() },
        UiDropdownItem(
            Lang.Hollowengine.Gui.Ide.File.RELOAD_CLIENT_RESOURCES.lang,
            mark = UiMenuParts.icon(Assets.Hollowengine.Textures.Gui.Icons.RELOAD_ID),
            tail = UiMenuParts.shortcut("F3+T"),
            separatorBefore = true,
        ) {
            ClientResources.reload()
        },
        // The server refuses the reload without operator rights anyway.
        UiDropdownItem(Lang.Hollowengine.Gui.Ide.File.RELOAD_SERVER_RESOURCES.lang, mark = UiMenuParts.icon(Assets.Hollowengine.Textures.Gui.Icons.RELOAD_ID)) {
            ReloadServerResourcesPacket().send()
        }.takeIf { operator },
        UiDropdownItem(Lang.Hollowengine.Gui.Ide.File.OPEN_MOD_FOLDER.lang, mark = UiMenuParts.icon(Assets.Hollowengine.Textures.Gui.Icons.Actions.REVEAL_ID)) {
            DesktopUtil.openInExplorer(DirectoryManager.HOLLOW_ENGINE.toFile())
        },
    )
}

/** Every tool window, ticked while it is on screen; picking one opens it or brings it to the front. */
internal fun hollowIdeWindowMenuItems(
    model: HollowIdeModel,
    dock: DockingState,
    contributed: List<HollowIdeToolWindow>,
    onResetLayout: () -> Unit,
): List<UiDropdownItem> {
    var separate = false
    val entries = if (contributed.isEmpty()) HollowIdeToolWindows.menu else HollowIdeToolWindows.menu + listOf(null) + contributed
    val windows = entries.mapNotNull { window ->
        if (window == null) {
            separate = true
            return@mapNotNull null
        }
        UiDropdownItem(
            label = window.title,
            mark = UiMenuParts.check(dock.isOnScreen(window.id)),
            separatorBefore = separate,
        ) {
            if (!dock.toggleOnScreen(window.id)) dock.openToolWindow(window, model)
        }.also { separate = false }
    }
    return windows + UiDropdownItem(
        label = DockLang.ShowStripes,
        mark = UiMenuParts.check(dock.stripesVisible),
        separatorBefore = true,
        closeOnClick = false,
    ) {
        dock.stripesVisible = !dock.stripesVisible
    } + UiDropdownItem(
        label = Lang.Hollowengine.Gui.Ide.Menu.RESET_LAYOUT.lang,
        onClick = onResetLayout,
    )
}

internal fun hollowIdeToolMenuItems(
    model: HollowIdeModel,
    dock: DockingState,
    operator: Boolean,
): List<UiDropdownItem> {
    fun gizmoMode(labelKey: String, mode: GizmoEditMode) = UiDropdownItem(
        label = labelKey.lang,
        mark = UiMenuParts.check(TransformGizmoEditor.isModeShown(mode)),
        closeOnClick = false,
    ) {
        TransformGizmoEditor.toggleMode(mode)
    }

    return buildList {
        if (operator) add(UiDropdownItem(
            label = Lang.Hollowengine.Gui.Ide.EDITOR_MODE.lang,
            mark = UiMenuParts.check(EditorMode.isEnabled),
            closeOnClick = false,
        ) {
            EditorMode.toggle()
        })
        if (operator && !isProduction) {
            add(gizmoMode(Lang.Hollowengine.Gui.Ide.Gizmo.TRANSLATE, GizmoEditMode.TRANSLATE))
            add(gizmoMode(Lang.Hollowengine.Gui.Ide.Gizmo.ROTATE, GizmoEditMode.ROTATE))
            add(gizmoMode(Lang.Hollowengine.Gui.Ide.Gizmo.SCALE, GizmoEditMode.SCALE))
        }
        if (!HollowEngineConfig.debugMode) return@buildList
        add(optionMenu(Lang.Hollowengine.Gui.Ide.LIGHT_CLUSTERS, ClusterDebug.entries, SceneLights.debug) {
            SceneLights.debug = it
        }.copy(separatorBefore = true))
        add(UiDropdownItem(
            label = HollowIdeToolWindows.UiProfiler.title,
            mark = UiMenuParts.check(dock.contains(UiProfilerId)),
            closeOnClick = false,
        ) {
            if (!dock.close(UiProfilerId)) dock.openToolWindow(HollowIdeToolWindows.UiProfiler, model)
        })
    }
}

private fun <E : Enum<E>> optionMenu(key: String, options: List<E>, selected: E, change: (E) -> Unit): UiDropdownItem {
    fun label(value: E) = "$key.${value.name.lowercase()}".lang
    return UiDropdownItem(
        label = key.lang,
        tail = UiMenuParts.shortcut(label(selected)),
        children = options.map { option ->
            UiDropdownItem(label(option), mark = UiMenuParts.radio(option == selected)) {
                if (option != selected) change(option)
            }
        },
    )
}

internal fun hollowIdeSettingsMenuItems(): List<UiDropdownItem> {
    return listOf(
        optionMenu(Lang.Hollowengine.Gui.Graphics.SHADOWS, LocalShadowQuality.entries, HollowEngineConfig.localShadowQuality) {
            HollowEngineConfig.localShadowQuality = it
        },
        optionMenu(Lang.Hollowengine.Gui.Graphics.VOLUMES, VolumeQuality.entries, HollowEngineConfig.volumeQuality) {
            HollowEngineConfig.volumeQuality = it
        },
        optionMenu(Lang.Hollowengine.Gui.Graphics.REFLECTIONS, ScreenReflectionQuality.entries, HollowEngineConfig.screenSpaceReflections) {
            HollowEngineConfig.screenSpaceReflections = it
        },
        UiDropdownItem.slider(
            Lang.Hollowengine.Gui.Ide.GUI_SCALE.lang,
            UiDropdownSlider(
                value = HollowIdeScale.guiScale,
                min = 0f,
                max = HollowIdeScale.MaxScale.toFloat(),
                step = 1f,
                valueLabel = { HollowIdeScale.label(it) },
                onCommit = { HollowIdeScale.guiScale = it },
            ),
        ).copy(separatorBefore = true),
    )
}

internal fun hollowIdeHelpMenuItems(onShowKeymap: () -> Unit): List<UiDropdownItem> {
    return listOf(
        UiDropdownItem(Lang.Hollowengine.Gui.Ide.DOCS.lang, mark = UiMenuParts.icon(Assets.Hollowengine.Textures.Gui.Icons.INFO_ID)) { openUrl(DocsUrl) },
        UiDropdownItem(Lang.Hollowengine.Gui.Ide.Menu.SHORTCUTS.lang, mark = UiMenuParts.icon(Assets.Hollowengine.Textures.Gui.Icons.KEYBOARD_ID), tail = UiMenuParts.shortcut(HollowKeys.KEYMAP.shortcut), onClick = onShowKeymap),
        UiDropdownItem("GitHub", mark = UiMenuParts.icon(Assets.Hollowengine.Textures.Gui.Icons.GITHUB_ID), separatorBefore = true) { openUrl(RepositoryUrl) },
        UiDropdownItem("Telegram", mark = UiMenuParts.icon(Assets.Hollowengine.Textures.Gui.Icons.TELEGRAM_ID)) { openUrl("https://t.me/hollowengine") },
        UiDropdownItem("Discord", mark = UiMenuParts.icon(Assets.Hollowengine.Textures.Gui.Icons.DISCORD_ID)) { openUrl("https://discord.gg/qKpPhkwGCY") },
    )
}
