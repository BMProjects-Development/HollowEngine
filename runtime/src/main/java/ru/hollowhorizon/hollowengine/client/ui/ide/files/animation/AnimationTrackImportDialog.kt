package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import androidx.compose.runtime.*
import net.minecraft.client.Minecraft
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClipConverter
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationTrackImporter
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationTrackImporter.ConflictMode
import ru.hollowhorizon.hollowengine.client.models.internal.animations.hasSceneMotion
import ru.hollowhorizon.hollowengine.client.models.internal.animations.isMotionSource
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.SceneAssetDrop
import ru.hollowhorizon.hollowengine.client.ui.ide.projectFiles
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdown
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.common.animation.AnimationAssets
import ru.hollowhorizon.hollowengine.common.animation.AnimationFormat
import ru.hollowhorizon.hollowengine.common.animation.NodeTrackProperty
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.fromReadablePath
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.toReadablePath
import ru.hollowhorizon.hollowengine.generated.Lang

private enum class ImportSourceKind { MODEL_CLIP, ANIM_FILE }

/**
 * Modal dialog for selectively importing or replacing [NodeTrackProperty] channels from an
 * embedded clip on the preview model or from another `.anim` file.
 */
@Composable
internal fun AnimationTrackImportDialog(
    session: AnimationTimelineSession,
    clips: List<AnimationClip>,
    model: Model?,
    onClose: () -> Unit,
) {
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
    var extractMotion by remember { mutableStateOf(false) }

    val selectedProperties = buildSet {
        if (importPos) add(NodeTrackProperty.POSITION)
        if (importRot) add(NodeTrackProperty.ROTATION)
        if (importScale) add(NodeTrackProperty.SCALE)
        if (importWeights) add(NodeTrackProperty.WEIGHTS)
    }

    val source = remember(sourceKind, clips, selectedClip, model, animPath) {
        when (sourceKind) {
            ImportSourceKind.MODEL_CLIP -> clips.firstOrNull { it.name == selectedClip }?.let {
                AnimationClipConverter.toAnimationAsset(it, model)
            }
            ImportSourceKind.ANIM_FILE -> animPath.takeIf(String::isNotBlank)?.let(::resolveAnimAsset)
        }
    }
    val document = session.document
    val revision = document.revision
    val plan = remember(source, revision, selectedProperties, nodesFilter, mode) {
        val filter = nodesFilter.split(',').map(String::trim).filter(String::isNotEmpty).toSet()
        source?.let {
            AnimationTrackImporter.plan(document.animation, it, selectedProperties, filter.ifEmpty { null }, mode)
        }
    }

    InspectorDialog("anim-import-tracks-dialog", animationText("import_tracks_title"), 380f, onClose) {
        Column(modifier = Modifier.size(100.percent, UiLength.Fit).gap(6.px)) {
            if (clips.isNotEmpty()) {
                Pills(
                    ImportSourceKind.entries,
                    sourceKind,
                    { kind ->
                        animationText(
                            if (kind == ImportSourceKind.MODEL_CLIP) "import_source_model" else "import_source_file",
                        )
                    },
                ) { sourceKind = it }
            }

            when (sourceKind) {
                ImportSourceKind.MODEL_CLIP -> {
                    if (clips.isEmpty()) {
                        Hint(animationText("no_clips"))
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
                        label = animationText("import_source_file"),
                        id = "import-tracks-file",
                        candidates = { listAvailableAnimAssets() },
                        exists = { path -> resolveAnimAsset(path) != null },
                    ) { animPath = it.trim() }
                }
            }

            FieldLabel(animationText("import_channels"), null)
            PillFlow(id = "import-tracks-channels") {
                Pill(animationText("import_channel_position"), importPos, id = "import-ch-pos") { importPos = !importPos }
                Pill(animationText("import_channel_rotation"), importRot, id = "import-ch-rot") { importRot = !importRot }
                Pill(animationText("import_channel_scale"), importScale, id = "import-ch-scale") {
                    importScale = !importScale
                }
                Pill(animationText("import_channel_weights"), importWeights, id = "import-ch-weights") {
                    importWeights = !importWeights
                }
            }

            FieldLabel(animationText("import_nodes_filter"), null)
            TextField(
                value = nodesFilter,
                id = "import-tracks-nodes",
                fontSize = 9f,
                placeholder = animationText("import_nodes_filter_placeholder"),
                tags = listOf("insp-input", "insp-inline-input"),
                modifier = Modifier.size(100.percent, 22.px),
                onChange = { nodesFilter = it },
            )

            FieldLabel(animationText("import_mode"), null)
            Pills(
                ConflictMode.entries,
                mode,
                { entry ->
                    animationText(if (entry == ConflictMode.ADD_MISSING) "import_mode_add" else "import_mode_replace")
                },
            ) { mode = it }

            BooleanField(animationText("extract_motion"), animationText("motion_import_hint"), extractMotion) {
                extractMotion = it
            }
            val problem = when {
                selectedProperties.isEmpty() -> animationText("import_select_channels")
                source == null || plan == null -> animationText("import_select_source")
                !plan.hasTracks && plan.skipped > 0 -> animationText("import_all_present")
                !plan.hasTracks -> animationText("import_no_matches")
                extractMotion && plan.imported.none { it.isMotionSource } -> animationText("import_no_motion_source")
                else -> null
            }
            if (problem != null) {
                Hint(problem)
            } else if (plan != null) {
                Hint(animationText("import_summary").format(plan.added, plan.replaced, plan.skipped))
                if (!extractMotion && document.animation.hasSceneMotion && plan.imported.any { it.isMotionSource }) {
                    Hint(animationText("import_existing_motion"))
                }
            }
            AnimationDialogActions(
                "import-tracks-cancel", "import-tracks-confirm",
                animationText(if (extractMotion) "import_next" else "import_confirm"),
                problem == null, onClose,
            ) {
                if (plan != null && revision == document.revision && !document.readOnly) {
                    onClose()
                    if (extractMotion) {
                        session.extraction.motion.open(plan)
                    } else {
                        document.edit(label = UndoLabel(Lang.Hollowengine.Gui.MontageEditor.IMPORT_TRACKS)) { plan.result }
                        session.timeline.clearSelection()
                        session.sync(model)
                    }
                }
            }
        }
    }
}

internal fun resolveAnimAsset(idOrPath: String) = AnimationAssets.of(idOrPath.trim(), client = true) ?: runCatching {
    val file = idOrPath.trim().fromReadablePath()
    if (file.isFile) AnimationFormat.read(file.readBytes()) else null
}.getOrNull()

internal fun listAvailableAnimAssets(): List<String> = buildList {
    val manager = Minecraft.getInstance().resourceManager
    if (manager != null) {
        listOf("animations", "models", "montages", "prefabs").forEach { root ->
            runCatching {
                manager.listResources(root) { EditorAssetRegistry.matchesType("anim", it.path) }
                    .keys.forEach { add(CompanionMeta.toHashReference(it.toString())) }
            }
        }
    }
    projectFiles()
        .filter { EditorAssetRegistry.matchesType("anim", it.name) }
        .mapNotNullTo(this) { SceneAssetDrop.animationReference(it.toReadablePath()) }
}.distinct().sorted()
