package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.Button
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiButtonKind
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdown
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.addons.HollowAddonEnvironment
import ru.hollowhorizon.hollowengine.bootstrap.runtime.RuntimePlatform
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

private const val LANG = "hollowengine.gui.ide.project"
private const val SettingsIcon = Assets.Hollowengine.Textures.Gui.Icons.OPTIONS_SVG_ID
private const val ImportIcon = Assets.Hollowengine.Textures.Gui.Icons.LOAD_ID
private const val ExportIcon = Assets.Hollowengine.Textures.Gui.Icons.EXPORT_ID

internal fun ExplorerMenuBuilder.projectActions(packaging: HollowIdeProjectPackaging) {
    action(Lang.Hollowengine.Gui.Ide.Project.SETTINGS.lang, SettingsIcon, run = packaging::openSettings)
    action(Lang.Hollowengine.Gui.Ide.Project.IMPORT.lang, ImportIcon, run = packaging::startImport)
    action(Lang.Hollowengine.Gui.Ide.Project.EXPORT.lang, ExportIcon, run = packaging::openExport)
}

@Composable
internal fun HollowIdeProjectDialogs(packaging: HollowIdeProjectPackaging) {
    packaging.settings?.let { SettingsDialog(packaging, it) }
    packaging.export?.let { ExportDialog(packaging, it) }
    packaging.import?.let { ImportDialog(packaging, it) }
    if (packaging.restartNotice) RestartNoticeDialog(packaging)
}

@Composable
private fun RestartNoticeDialog(packaging: HollowIdeProjectPackaging) {
    ProjectDialog("project-restart-notice", Lang.Hollowengine.Gui.Ide.Project.Create.RESTART_TITLE.lang, packaging::dismissRestartNotice) {
        Paragraph(Lang.Hollowengine.Gui.Ide.Project.Create.RESTART_MESSAGE.lang)
        Actions {
            DialogButton("project-restart-notice-ok", Lang.Hollowengine.Gui.Ide.Project.CLOSE.lang, primary = true, onClick = packaging::dismissRestartNotice)
        }
    }
}

@Composable
private fun SettingsDialog(packaging: HollowIdeProjectPackaging, form: ProjectSettingsForm) {
    val title = if (form.isInitialSetup) Lang.Hollowengine.Gui.Ide.Project.Create.TITLE.lang else Lang.Hollowengine.Gui.Ide.Project.Settings.TITLE.lang
    ProjectDialog("project-settings", title, packaging::cancelSettings, dismissible = !form.isInitialSetup) {
        val focus = LocalUiFocusRequester.current
        LaunchedEffect(Unit) { focus.request("project-settings-id") }
        if (form.isInitialSetup) Paragraph(Lang.Hollowengine.Gui.Ide.Project.Create.HINT.lang, "project-dialog-hint")
        val viewport = LocalUiViewport.current
        Column(
            id = "project-settings-fields",
            tags = listOf("project-dialog-scroll"),
            modifier = Modifier.size(100.percent, UiLength.Fit)
                .maxSize(height = (viewport.height - DialogChromeHeight).coerceAtLeast(MinScrollHeight).px)
                .scrollable(horizontal = false, hasHorizontalScrollbar = false),
        ) {
            Field(Lang.Hollowengine.Gui.Ide.Project.Field.ID.lang, form.id, "project-settings-id", Lang.Hollowengine.Gui.Ide.Project.Field.Id.HINT.lang) { form.id = it }
            Field(Lang.Hollowengine.Gui.Ide.Project.Field.NAME.lang, form.name, "project-settings-name", form.id) { form.name = it }
            Field(Lang.Hollowengine.Gui.Ide.Project.Field.VERSION.lang, form.version, "project-settings-version") { form.version = it }
            EnvironmentField(form)
            PlatformField(form)
            Field(Lang.Hollowengine.Gui.Ide.Project.Field.DESCRIPTION.lang, form.description, "project-settings-description") {
                form.description = it
            }
            Field(
                Lang.Hollowengine.Gui.Ide.Project.Field.AUTHORS.lang,
                form.authors,
                "project-settings-authors",
                Lang.Hollowengine.Gui.Ide.Project.Field.Authors.HINT.lang
            ) {
                form.authors = it
            }
            Field(Lang.Hollowengine.Gui.Ide.Project.Field.LICENSE.lang, form.license, "project-settings-license", "All Rights Reserved") {
                form.license = it
            }
            Field(
                Lang.Hollowengine.Gui.Ide.Project.Field.ICON.lang,
                form.icon,
                "project-settings-icon",
                Lang.Hollowengine.Gui.Ide.Project.Field.Icon.HINT.lang
            ) { form.icon = it }
            if (form.dependencyChoices.isNotEmpty()) {
                Text(Lang.Hollowengine.Gui.Ide.Project.Field.DEPENDENCIES.lang, tags = listOf("project-dialog-label"))
                CheckboxList("project-settings-dependencies") {
                    form.dependencyChoices.forEach { addon ->
                        CheckboxRow("project-dependency-$addon", addon, addon in form.dependencies) {
                            form.toggleDependency(addon, it)
                        }
                    }
                }
            }
            ModDependenciesField(form)
        }
        Errors(form.errors)
        Actions {
            if (form.isInitialSetup) {
                DialogButton("project-settings-import", Lang.Hollowengine.Gui.Ide.Project.IMPORT.lang, onClick = packaging::startImport)
            } else {
                DialogButton("project-settings-cancel", Lang.Hollowengine.Gui.Ide.Project.CANCEL.lang, onClick = packaging::cancelSettings)
            }
            val confirmLabel = if (form.isInitialSetup) Lang.Hollowengine.Gui.Ide.Project.Create.BUTTON.lang else Lang.Hollowengine.Gui.Ide.Project.SAVE.lang
            DialogButton("project-settings-save", confirmLabel, primary = true, onClick = packaging::saveSettings)
        }
    }
}

@Composable
private fun EnvironmentField(form: ProjectSettingsForm) {
    var expanded by remember { mutableStateOf(false) }
    Column(tags = listOf("project-dialog-field"), modifier = Modifier.size(100.percent, UiLength.Fit)) {
        Text(Lang.Hollowengine.Gui.Ide.Project.Field.ENVIRONMENT.lang, tags = listOf("project-dialog-label"))
        UiDropdown(
            id = "project-settings-environment",
            label = form.environment.label(),
            expanded = expanded,
            onExpandedChange = { expanded = it },
            items = ProjectSettingsForm.environments.map { environment ->
                UiDropdownItem(environment.label(), mark = UiMenuParts.radio(environment == form.environment)) {
                    form.environment = environment
                }
            },
            tags = listOf("project-dialog-dropdown"),
        )
    }
}

private fun HollowAddonEnvironment.label(): String = "$LANG.environment.${name.lowercase()}".lang

@Composable
private fun PlatformField(form: ProjectSettingsForm) {
    Column(tags = listOf("project-dialog-field"), modifier = Modifier.size(100.percent, UiLength.Fit)) {
        Text(Lang.Hollowengine.Gui.Ide.Project.Field.PLATFORM.lang, tags = listOf("project-dialog-label"))
        Paragraph(Lang.Hollowengine.Gui.Ide.Project.Field.Platform.HINT.lang, "project-dialog-hint")
        RuntimePlatform.entries.forEach { loader ->
            CheckboxRow("project-platform-${loader.id()}", loader.displayName(), form.platform.names(loader)) { checked ->
                form.platform = form.platform.with(loader, checked)
            }
        }
    }
}

@Composable
private fun ModDependenciesField(form: ProjectSettingsForm) {
    Column(tags = listOf("project-dialog-field"), modifier = Modifier.size(100.percent, UiLength.Fit)) {
        Text(Lang.Hollowengine.Gui.Ide.Project.Field.MODS.lang, tags = listOf("project-dialog-label"))
        Paragraph(Lang.Hollowengine.Gui.Ide.Project.Field.Mods.HINT.lang, "project-dialog-hint")
        TextField(
            value = form.modFilter,
            onChange = { form.modFilter = it },
            placeholder = Lang.Hollowengine.Gui.Ide.Project.Field.Mods.FILTER.lang,
            id = "project-settings-mod-filter",
            tags = listOf("project-dialog-input"),
            modifier = Modifier.size(100.percent, 22.px),
        )
        CheckboxList("project-settings-mods") {
            val mods = form.visibleModChoices
            if (mods.isEmpty()) Paragraph(Lang.Hollowengine.Gui.Ide.Project.Field.Mods.NONE.lang, "project-dialog-hint")
            mods.forEach { mod ->
                val label = when {
                    !form.isInstalled(mod) -> Lang.Hollowengine.Gui.Ide.Project.Field.Mods.MISSING.lang(mod.id)
                    mod.name == mod.id -> mod.id
                    else -> "${mod.name} (${mod.id})"
                }
                CheckboxRow("project-mod-${mod.id}", label, mod.id in form.modDependencies) {
                    form.toggleModDependency(mod.id, it)
                }
            }
        }
    }
}

@Composable
private fun CheckboxList(id: String, content: HollowUiContent) {
    Column(
        id = id,
        tags = listOf("project-dialog-dependencies"),
        modifier = Modifier.size(100.percent, UiLength.Fit).maxSize(height = CheckboxListHeight.px)
            .scrollable(horizontal = false, hasHorizontalScrollbar = false),
        content = content,
    )
}

@Composable
private fun CheckboxRow(id: String, label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        tags = listOf("project-dialog-checkbox-row"),
        modifier = Modifier.alignItems(vertical = UiAlign.CENTER),
    ) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange, id = id)
        Text(label)
    }
}

private const val DialogChromeHeight = 140f
private const val MinScrollHeight = 120f
private const val CheckboxListHeight = 96f

@Composable
private fun ExportDialog(packaging: HollowIdeProjectPackaging, form: ProjectExportForm) {
    ProjectDialog("project-export", Lang.Hollowengine.Gui.Ide.Project.Export.TITLE.lang, packaging::cancelExport) {
        val result = form.result
        if (result != null) {
            Paragraph(Lang.Hollowengine.Gui.Ide.Project.Export.DONE_MESSAGE.lang(result.absolutePath))
            Actions {
                DialogButton("project-export-show", Lang.Hollowengine.Gui.Ide.Project.SHOW_IN_EXPLORER.lang, onClick = packaging::showExported)
                DialogButton(
                    "project-export-close",
                    Lang.Hollowengine.Gui.Ide.Project.CLOSE.lang,
                    primary = true,
                    onClick = packaging::cancelExport
                )
            }
        } else {
            val properties = packaging.properties
            val blocked = properties.problems().isNotEmpty()
            Paragraph("${properties.displayName} (${properties.id})")
            Field(Lang.Hollowengine.Gui.Ide.Project.Field.VERSION.lang, form.version, "project-export-version") { form.version = it }
            val focus = LocalUiFocusRequester.current
            LaunchedEffect(Unit) { focus.request("project-export-version") }
            Row(
                tags = listOf("project-dialog-checkbox-row"),
                modifier = Modifier.alignItems(vertical = UiAlign.CENTER),
            ) {
                Checkbox(
                    checked = form.includeSources,
                    onCheckedChange = { form.includeSources = it },
                    id = "project-export-sources",
                )
                Text(Lang.Hollowengine.Gui.Ide.Project.Export.SOURCES.lang)
            }
            Paragraph(Lang.Hollowengine.Gui.Ide.Project.Export.Sources.HINT.lang, "project-dialog-hint")
            Text(Lang.Hollowengine.Gui.Ide.Project.Export.OUTPUT.lang, tags = listOf("project-dialog-label"))
            Row(
                tags = listOf("project-dialog-path-row"),
                modifier = Modifier.size(100.percent, UiLength.Fit).alignItems(vertical = UiAlign.CENTER),
            ) {
                Text(
                    form.output.absolutePath,
                    tags = listOf("project-dialog-path"),
                    modifier = Modifier.size(0.px, UiLength.Fit).grow(1f).textWrap(),
                )
                DialogButton(
                    "project-export-choose",
                    Lang.Hollowengine.Gui.Ide.Project.CHOOSE.lang,
                    enabled = !form.running,
                    onClick = packaging::chooseExportFile,
                )
            }
            Errors(form.errors)
            if (form.running) Paragraph(form.progress, "project-dialog-progress")
            Actions {
                DialogButton(
                    "project-export-cancel",
                    Lang.Hollowengine.Gui.Ide.Project.CANCEL.lang,
                    enabled = !form.running,
                    onClick = packaging::cancelExport,
                )
                DialogButton(
                    "project-export-run",
                    Lang.Hollowengine.Gui.Ide.Project.Export.BUTTON.lang,
                    primary = true,
                    enabled = !form.running && !blocked,
                    onClick = packaging::runExport,
                )
            }
        }
    }
}

@Composable
private fun ImportDialog(packaging: HollowIdeProjectPackaging, form: ProjectImportForm) {
    ProjectDialog("project-import", Lang.Hollowengine.Gui.Ide.Project.Import.TITLE.lang, packaging::cancelImport) {
        val plan = form.plan
        if (plan == null) {
            Errors(form.errors)
            Actions {
                DialogButton(
                    "project-import-close",
                    Lang.Hollowengine.Gui.Ide.Project.CLOSE.lang,
                    primary = true,
                    onClick = packaging::cancelImport
                )
            }
        } else {
            Paragraph(
                Lang.Hollowengine.Gui.Ide.Project.Import.QUESTION.lang(
                    plan.properties.displayName,
                    plan.properties.version,
                    form.file.name
                )
            )
            Paragraph(Lang.Hollowengine.Gui.Ide.Project.Import.WARNING.lang, "project-dialog-warning")
            plan.conflictingAddon?.let { addon ->
                Paragraph(
                    Lang.Hollowengine.Gui.Ide.Project.Import.CONFLICT.lang(addon),
                    "project-dialog-warning"
                )
            }
            Errors(form.errors)
            Actions {
                DialogButton(
                    "project-import-cancel",
                    Lang.Hollowengine.Gui.Ide.Project.CANCEL.lang,
                    enabled = !form.running,
                    onClick = packaging::cancelImport,
                )
                DialogButton(
                    "project-import-run",
                    Lang.Hollowengine.Gui.Ide.Project.Import.BUTTON.lang,
                    primary = true,
                    enabled = !form.running,
                    onClick = packaging::confirmImport,
                )
            }
        }
    }
}

@Composable
internal fun ProjectDialog(
    id: String,
    title: String,
    onDismiss: () -> Unit,
    dismissible: Boolean = true,
    content: HollowUiContent,
) {
    Popup(
        anchorBounds = LocalUiViewport.current,
        alignment = UiPopupAlignment.Centered,
        id = "$id-popup",
        tags = listOf("dropdown-popup", "project-dialog"),
        layer = 100,
        modal = true,
        onDismiss = if (dismissible) onDismiss else ({}),
    ) {
        Column(
            id = id,
            tags = listOf("project-dialog-content"),
            modifier = Modifier.size(340.px, UiLength.Fit),
        ) {
            Text(title, tags = listOf("project-dialog-title"))
            content()
        }
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    id: String,
    placeholder: String = "",
    onChange: (String) -> Unit,
) {
    Column(tags = listOf("project-dialog-field"), modifier = Modifier.size(100.percent, UiLength.Fit)) {
        Text(label, tags = listOf("project-dialog-label"))
        TextField(
            value = value,
            onChange = onChange,
            placeholder = placeholder,
            id = id,
            tags = listOf("project-dialog-input"),
            modifier = Modifier.size(100.percent, 22.px),
        )
    }
}

@Composable
internal fun Paragraph(text: String, tag: String = "project-dialog-text") {
    Text(text, tags = listOf(tag), modifier = Modifier.size(100.percent, UiLength.Fit).textWrap())
}

@Composable
private fun Errors(errors: List<String>) {
    errors.forEach { error -> Paragraph(error, "project-dialog-error") }
}

@Composable
internal fun Actions(content: HollowUiContent) {
    Row(
        tags = listOf("project-dialog-actions"),
        modifier = Modifier.size(100.percent, UiLength.Fit).alignItems(horizontal = UiAlign.END),
        content = content,
    )
}

@Composable
internal fun DialogButton(
    id: String,
    label: String,
    primary: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) = Button(
    label,
    id = id,
    kind = if (primary) UiButtonKind.PRIMARY else UiButtonKind.NORMAL,
    enabled = enabled,
    tags = listOf("project-dialog-button"),
    onClick = onClick,
)
