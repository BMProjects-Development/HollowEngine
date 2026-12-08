package ru.hollowhorizon.hollowengine.client.ui.ide.files.montage

import androidx.compose.runtime.*
import net.minecraft.client.Minecraft
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationTrackImporter
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationTrackImporter.ConflictMode
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.SceneAssetDrop
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdown
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.common.animation.AnimationAssets
import ru.hollowhorizon.hollowengine.common.animation.AnimationFormat
import ru.hollowhorizon.hollowengine.common.animation.NodeTrackProperty
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.fromReadablePath
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.toReadablePath
import java.nio.file.Files
import kotlin.io.path.extension

private enum class ImportSourceKind { MODEL_CLIP, ANIM_FILE }

/**
 * Modal dialog for selectively importing or replacing [NodeTrackProperty] channels from an
 * embedded clip on the preview model or from another `.anim` file.
 */
@Composable
internal fun MontageTrackImportDialog(state: MontageEditorState, onClose: () -> Unit) {
    val clips = state.viewer.animations
    var sourceKind by remember(clips.isNotEmpty()) {
        mutableStateOf(if (clips.isNotEmpty()) ImportSourceKind.MODEL_CLIP else ImportSourceKind.ANIM_FILE)
    }
    var selectedClip by remember(clips) { mutableStateOf(clips.firstOrNull()?.name.orEmpty()) }
    var clipMenuOpen by remember { mutableStateOf(false) }
    var animPath by remember { mutableStateOf("") }
    var nodesFilter by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf(ConflictMode.ADD_MISSING) }

    var importPos by remember { mutableStateOf(true) }
    var importRot by remember { mutableStateOf(true) }
    var importScale by remember { mutableStateOf(true) }
    var importWeights by remember { mutableStateOf(false) }

    val selectedProperties = buildSet {
        if (importPos) add(NodeTrackProperty.POSITION)
        if (importRot) add(NodeTrackProperty.ROTATION)
        if (importScale) add(NodeTrackProperty.SCALE)
        if (importWeights) add(NodeTrackProperty.WEIGHTS)
    }

    val canImport = selectedProperties.isNotEmpty() && when (sourceKind) {
        ImportSourceKind.MODEL_CLIP -> clips.any { it.name == selectedClip }
        ImportSourceKind.ANIM_FILE -> animPath.isNotBlank() && resolveAnimAsset(animPath) != null
    }

    InspectorDialog("anim-import-tracks-dialog", montageText("import_tracks_title"), 380f, onClose) {
        Column(modifier = Modifier.size(100.percent, UiLength.Fit).gap(6.px)) {
            if (clips.isNotEmpty()) {
                Pills(
                    ImportSourceKind.entries,
                    sourceKind,
                    { kind ->
                        montageText(
                            if (kind == ImportSourceKind.MODEL_CLIP) "import_source_model" else "import_source_file"
                        )
                    },
                ) { sourceKind = it }
            }

            when (sourceKind) {
                ImportSourceKind.MODEL_CLIP -> {
                    if (clips.isEmpty()) {
                        Hint(montageText("no_clips"))
                    } else {
                        UiDropdown(
                            id = "import-tracks-clip",
                            label = selectedClip.ifBlank { clips.first().name },
                            expanded = clipMenuOpen,
                            onExpandedChange = { clipMenuOpen = it },
                            items = clips.map { clip ->
                                UiDropdownItem(
                                    label = clip.name,
                                    mark = UiMenuParts.radio(clip.name == selectedClip),
                                ) { selectedClip = clip.name }
                            },
                        )
                    }
                }

                ImportSourceKind.ANIM_FILE -> {
                    AssetPathField(
                        value = animPath,
                        label = montageText("import_source_file"),
                        id = "import-tracks-file",
                        candidates = { listAvailableAnimAssets() },
                        exists = { path -> resolveAnimAsset(path) != null },
                    ) { animPath = it.trim() }
                }
            }

            FieldLabel(montageText("import_channels"), null)
            PillFlow(id = "import-tracks-channels") {
                Pill(montageText("import_channel_position"), importPos, id = "import-ch-pos") { importPos = !importPos }
                Pill(montageText("import_channel_rotation"), importRot, id = "import-ch-rot") { importRot = !importRot }
                Pill(montageText("import_channel_scale"), importScale, id = "import-ch-scale") {
                    importScale = !importScale
                }
                Pill(montageText("import_channel_weights"), importWeights, id = "import-ch-weights") {
                    importWeights = !importWeights
                }
            }

            FieldLabel(montageText("import_nodes_filter"), null)
            TextField(
                value = nodesFilter,
                id = "import-tracks-nodes",
                fontSize = 9f,
                placeholder = montageText("import_nodes_filter_placeholder"),
                tags = listOf("insp-input", "insp-inline-input"),
                modifier = Modifier.size(100.percent, 22.px),
                onChange = { nodesFilter = it },
            )

            FieldLabel(montageText("import_mode"), null)
            Pills(
                ConflictMode.entries,
                mode,
                { entry ->
                    montageText(if (entry == ConflictMode.ADD_MISSING) "import_mode_add" else "import_mode_replace")
                },
            ) { mode = it }

            Row(modifier = Modifier.size(100.percent, UiLength.Fit).gap(4.px)) {
                Box(modifier = Modifier.grow(1f))
                InspectorButton(montageText("import_cancel")) { onClose() }
                InspectorButton(montageText("import_confirm"), tags = listOf("primary")) {
                    if (!canImport) return@InspectorButton
                    val nodeSet = nodesFilter.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                        .takeIf { it.isNotEmpty() }
                    val updated = when (sourceKind) {
                        ImportSourceKind.MODEL_CLIP -> {
                            val clip = clips.firstOrNull { it.name == selectedClip } ?: return@InspectorButton
                            AnimationTrackImporter.importFromClip(
                                target = state.document.montage,
                                clip = clip,
                                model = state.viewer.modelFlow.value,
                                properties = selectedProperties,
                                nodes = nodeSet,
                                mode = mode,
                            )
                        }

                        ImportSourceKind.ANIM_FILE -> {
                            val sourceAsset = resolveAnimAsset(animPath) ?: return@InspectorButton
                            AnimationTrackImporter.importTracks(
                                target = state.document.montage,
                                source = sourceAsset,
                                properties = selectedProperties,
                                nodes = nodeSet,
                                mode = mode,
                            )
                        }
                    }
                    state.document.edit(label = UndoLabel(montageKey("import_tracks"))) { updated }
                    state.session.sync(state.viewer.modelFlow.value)
                    onClose()
                }
            }
        }
    }
}

internal fun resolveAnimAsset(idOrPath: String) = AnimationAssets.of(idOrPath.trim(), client = true) ?: runCatching {
    val file = idOrPath.trim().fromReadablePath()
    if (file.isFile) AnimationFormat.read(file.readText()) else null
}.getOrNull()

internal fun listAvailableAnimAssets(): List<String> = buildList {
    val manager = Minecraft.getInstance().resourceManager
    if (manager != null) {
        listOf("animations", "models", "montages", "prefabs").forEach { root ->
            runCatching {
                manager.listResources(root) {
                    it.path.endsWith(".anim", ignoreCase = true) || it.path.endsWith(".montage", ignoreCase = true)
                }.keys.forEach { add(CompanionMeta.toHashReference(it.toString())) }
            }
        }
    }
    val projectRoot = DirectoryManager.HOLLOW_ENGINE
    if (Files.isDirectory(projectRoot)) {
        runCatching {
            Files.walk(projectRoot, 8).use { stream ->
                stream.filter { Files.isRegularFile(it) && (it.extension == "anim" || it.extension == "montage") }
                    .forEach { file ->
                        SceneAssetDrop.animationReference(file.toReadablePath())?.let(::add)
                    }
            }
        }
    }
}.distinct().sorted()
