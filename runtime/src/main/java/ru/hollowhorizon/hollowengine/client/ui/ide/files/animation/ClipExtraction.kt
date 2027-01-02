package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOverlay
import ru.hollowhorizon.hollowengine.client.ui.ide.files.EmbeddedSceneDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimationDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.SceneAnimationHost
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.SceneEditorState
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.generated.Lang

internal class ClipExtraction(
    private val session: AnimationTimelineSession,
    private val selection: () -> ClipSelection?,
) {
    var project: ClipProject? = null
    val motion = MotionExtractionAction(session)
    var request by mutableStateOf<ClipSelection?>(null)
    private var revision = -1

    fun menu(): List<UiDropdownItem> {
        if (project == null || session.document.readOnly) return emptyList()
        val commands = if (motion.available) listOf(UiDropdownItem(animationText("extract_motion")) {
            motion.open()
        }) else emptyList()
        val range = selection() ?: return commands
        return commands + UiDropdownItem(animationText("extract_clip")) {
            revision = session.document.revision
            session.timeline.isPlaying = false
            request = range
        }
    }

    fun create(name: String, range: ClipSelection) {
        check(revision == session.document.revision)
        checkNotNull(project).extract(session.document, range, name) { placement ->
            session.timeline.clearSelection()
            session.sync()
            if (placement != null) {
                session.clips.rootLane.isListed = true
                session.clips.selectClipsById(listOf(placement.id))
            }
        }
        request = null
    }
}

private fun animationHost(document: Any): SceneAnimationHost? {
    val prefab = when (document) {
        is EmbeddedSceneDocument<*> -> document.prefabDocument
        is HollowIdeVfxDocument -> document.prefabDocument
        is HollowIdePrefabDocument -> document
        else -> return null
    }
    return (prefab.existingEditorState as? SceneEditorState)?.animations
}

private fun animationIfOpen(document: Any) = document as? HollowIdeAnimationDocument ?: animationHost(document)?.document

private fun clipProject(session: AnimationTimelineSession, path: String, host: SceneAnimationHost?): ClipProject {
    fun otherFiles() = HollowIdeOverlay.localProjectFiles().filter { animationIfOpen(it.document) !== session.document }
    return ClipProject(
        DirectoryManager.HOLLOW_ENGINE, path, host?.assetPath?.takeIf { it.isNotBlank() },
        open = { file ->
            otherFiles().any { it.projectPath == file || animationHost(it.document)?.activeOption?.filePath == file }
        },
        referenced = { id ->
            val location = AnimationAssets.locationOf(id)
            otherFiles().any { file ->
                animationIfOpen(file.document)?.animation?.clips?.any { AnimationAssets.locationOf(it.clip) == location } == true
            }
        },
        current = { host?.document?.takeIf { host.activeOption?.filePath == path } },
        changed = {
            host?.refreshOptions()
            HollowIdeOverlay.refreshProject()
        },
    )
}

@Composable
internal fun ClipExtractionDialog(session: AnimationTimelineSession, path: String, host: SceneAnimationHost? = null) {
    val extraction = session.extraction
    val project = remember(session, path) { clipProject(session, path, host) }
    val movable = host == null || host.canMoveScene
    DisposableEffect(extraction, project, movable) {
        extraction.project = project
        extraction.motion.available = movable
        onDispose {
            extraction.project = null
            extraction.motion.available = false
            extraction.motion.close()
        }
    }
    if (movable) MotionExtractionDialog(extraction.motion)
    val selected = extraction.request ?: return
    var name by remember(selected) { mutableStateOf(project.suggest()) }
    var start by remember(selected) { mutableStateOf(selected.start) }
    var end by remember(selected) { mutableStateOf(selected.end) }
    var error by remember(selected) { mutableStateOf(false) }
    val duration = session.document.animation.duration
    val valid = remember(name) { project.available(name) }
    fun close() { extraction.request = null }
    InspectorDialog("animation-extract", animationText("extract_clip"), 330f, ::close) {
        Column(modifier = Modifier.size(100.percent, UiLength.Fit).gap(6.px)) {
            FieldLabel(animationText("clip_name"), null)
            TextField(
                value = name, id = "clip-name", fontSize = 9f, tags = listOf("insp-input", "insp-inline-input"),
                modifier = Modifier.size(100.percent, 22.px), onChange = { name = it; error = false },
            )
            NumberRow(animationText("start"), start, id = "extract-start", min = 0f, max = selected.start) { start = it }
            NumberRow(animationText("extract_end"), end, id = "extract-end", min = selected.end, max = duration) { end = it }
            val span = end - start
            val conflict = project.sourceOpenElsewhere()
            val hint = when {
                conflict -> "extract_source_open"
                error -> "extract_error"
                !valid -> "extract_name_error"
                span <= AnimationClipPlacement.DURATION_EPSILON -> "extract_range"
                else -> "extract_interval"
            }
            Text(animationText(hint), modifier = Modifier.fontSize(9f))
            AnimationDialogActions(
                "clip-cancel", "clip-create", Lang.Hollowengine.Gui.PrefabEditor.CREATE.lang,
                !conflict && valid && span > AnimationClipPlacement.DURATION_EPSILON, ::close,
            ) {
                runCatching { extraction.create(name, selected.copy(start = start, end = end)) }
                    .onFailure { error = true }
            }
        }
    }
}

@Composable
internal fun AnimationDialogActions(
    cancelId: String,
    confirmId: String,
    confirmLabel: String,
    enabled: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    Row(modifier = Modifier.size(100.percent, UiLength.Fit).gap(4.px)) {
        val action = Modifier.size(0.px, 22.px).grow(1f)
        Button(animationText("import_cancel"), id = cancelId, modifier = action, onClick = onCancel)
        Button(confirmLabel, id = confirmId, modifier = action, kind = UiButtonKind.PRIMARY,
            enabled = enabled, onClick = onConfirm)
    }
}
