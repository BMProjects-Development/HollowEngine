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

private const val LANG = "hollowengine.gui.ide.project"
private const val SettingsIcon = "hollowengine:textures/gui/icons/options.svg"
private const val ImportIcon = "hollowengine:textures/gui/icons/load.svg"
private const val ExportIcon = "hollowengine:textures/gui/icons/export.svg"

/** What can be done with the project as a whole, at the right end of the project tree's tab bar. */
@Composable
internal fun HollowIdeProjectActions(packaging: HollowIdeProjectPackaging) {
    PanelActions {
        PanelActionButton(
            "project-settings-button",
            SettingsIcon,
            "$LANG.settings".lang,
            onClick = packaging::openSettings
        )
        PanelActionButton("project-import-button", ImportIcon, "$LANG.import".lang, onClick = packaging::startImport)
        PanelActionButton("project-export-button", ExportIcon, "$LANG.export".lang, onClick = packaging::openExport)
    }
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
    ProjectDialog("project-restart-notice", "$LANG.create.restart_title".lang, packaging::dismissRestartNotice) {
        Paragraph("$LANG.create.restart_message".lang)
        Actions {
            DialogButton("project-restart-notice-ok", "$LANG.close".lang, primary = true, onClick = packaging::dismissRestartNotice)
        }
    }
}

@Composable
private fun SettingsDialog(packaging: HollowIdeProjectPackaging, form: ProjectSettingsForm) {
    val title = if (form.isInitialSetup) "$LANG.create.title".lang else "$LANG.settings.title".lang
    ProjectDialog("project-settings", title, packaging::cancelSettings, dismissible = !form.isInitialSetup) {
        val focus = LocalUiFocusRequester.current
        LaunchedEffect(Unit) { focus.request("project-settings-id") }
        if (form.isInitialSetup) Paragraph("$LANG.create.hint".lang, "project-dialog-hint")
        val viewport = LocalUiViewport.current
        Column(
            id = "project-settings-fields",
            tags = listOf("project-dialog-scroll"),
            modifier = Modifier.size(100.percent, UiLength.Fit)
                .maxSize(height = (viewport.height - DialogChromeHeight).coerceAtLeast(MinScrollHeight).px)
                .scrollable(horizontal = false, hasHorizontalScrollbar = false),
        ) {
            Field("$LANG.field.id".lang, form.id, "project-settings-id", "$LANG.field.id.hint".lang) { form.id = it }
            Field("$LANG.field.name".lang, form.name, "project-settings-name", form.id) { form.name = it }
            Field("$LANG.field.version".lang, form.version, "project-settings-version") { form.version = it }
            EnvironmentField(form)
            PlatformField(form)
            Field("$LANG.field.description".lang, form.description, "project-settings-description") {
                form.description = it
            }
            Field(
                "$LANG.field.authors".lang,
                form.authors,
                "project-settings-authors",
                "$LANG.field.authors.hint".lang
            ) {
                form.authors = it
            }
            Field("$LANG.field.license".lang, form.license, "project-settings-license", "All Rights Reserved") {
                form.license = it
            }
            Field(
                "$LANG.field.icon".lang,
                form.icon,
                "project-settings-icon",
                "$LANG.field.icon.hint".lang
            ) { form.icon = it }
            if (form.dependencyChoices.isNotEmpty()) {
                Text("$LANG.field.dependencies".lang, tags = listOf("project-dialog-label"))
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
                DialogButton("project-settings-import", "$LANG.import".lang, onClick = packaging::startImport)
            } else {
                DialogButton("project-settings-cancel", "$LANG.cancel".lang, onClick = packaging::cancelSettings)
            }
            val confirmLabel = if (form.isInitialSetup) "$LANG.create.button".lang else "$LANG.save".lang
            DialogButton("project-settings-save", confirmLabel, primary = true, onClick = packaging::saveSettings)
        }
    }
}

@Composable
private fun EnvironmentField(form: ProjectSettingsForm) {
    var expanded by remember { mutableStateOf(false) }
    Column(tags = listOf("project-dialog-field"), modifier = Modifier.size(100.percent, UiLength.Fit)) {
        Text("$LANG.field.environment".lang, tags = listOf("project-dialog-label"))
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
        Text("$LANG.field.platform".lang, tags = listOf("project-dialog-label"))
        Paragraph("$LANG.field.platform.hint".lang, "project-dialog-hint")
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
        Text("$LANG.field.mods".lang, tags = listOf("project-dialog-label"))
        Paragraph("$LANG.field.mods.hint".lang, "project-dialog-hint")
        TextField(
            value = form.modFilter,
            onChange = { form.modFilter = it },
            placeholder = "$LANG.field.mods.filter".lang,
            id = "project-settings-mod-filter",
            tags = listOf("project-dialog-input"),
            modifier = Modifier.size(100.percent, 22.px),
        )
        CheckboxList("project-settings-mods") {
            val mods = form.visibleModChoices
            if (mods.isEmpty()) Paragraph("$LANG.field.mods.none".lang, "project-dialog-hint")
            mods.forEach { mod ->
                val label = when {
                    !form.isInstalled(mod) -> "$LANG.field.mods.missing".lang(mod.id)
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
    ProjectDialog("project-export", "$LANG.export.title".lang, packaging::cancelExport) {
        val result = form.result
        if (result != null) {
            Paragraph("$LANG.export.done_message".lang(result.absolutePath))
            Actions {
                DialogButton("project-export-show", "$LANG.show_in_explorer".lang, onClick = packaging::showExported)
                DialogButton(
                    "project-export-close",
                    "$LANG.close".lang,
                    primary = true,
                    onClick = packaging::cancelExport
                )
            }
        } else {
            val properties = packaging.properties
            val blocked = properties.problems().isNotEmpty()
            Paragraph("${properties.displayName} (${properties.id})")
            Field("$LANG.field.version".lang, form.version, "project-export-version") { form.version = it }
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
                Text("$LANG.export.sources".lang)
            }
            Paragraph("$LANG.export.sources.hint".lang, "project-dialog-hint")
            Text("$LANG.export.output".lang, tags = listOf("project-dialog-label"))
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
                    "$LANG.choose".lang,
                    enabled = !form.running,
                    onClick = packaging::chooseExportFile,
                )
            }
            Errors(form.errors)
            if (form.running) Paragraph(form.progress, "project-dialog-progress")
            Actions {
                DialogButton(
                    "project-export-cancel",
                    "$LANG.cancel".lang,
                    enabled = !form.running,
                    onClick = packaging::cancelExport,
                )
                DialogButton(
                    "project-export-run",
                    "$LANG.export.button".lang,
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
    ProjectDialog("project-import", "$LANG.import.title".lang, packaging::cancelImport) {
        val plan = form.plan
        if (plan == null) {
            Errors(form.errors)
            Actions {
                DialogButton(
                    "project-import-close",
                    "$LANG.close".lang,
                    primary = true,
                    onClick = packaging::cancelImport
                )
            }
        } else {
            Paragraph(
                "$LANG.import.question".lang(
                    plan.properties.displayName,
                    plan.properties.version,
                    form.file.name
                )
            )
            Paragraph("$LANG.import.warning".lang, "project-dialog-warning")
            plan.conflictingAddon?.let { addon ->
                Paragraph(
                    "$LANG.import.conflict".lang(addon),
                    "project-dialog-warning"
                )
            }
            Errors(form.errors)
            Actions {
                DialogButton(
                    "project-import-cancel",
                    "$LANG.cancel".lang,
                    enabled = !form.running,
                    onClick = packaging::cancelImport,
                )
                DialogButton(
                    "project-import-run",
                    "$LANG.import.button".lang,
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
