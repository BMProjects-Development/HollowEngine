package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.models.internal.animations.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.Axis
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.scene.SceneObject

/** An import stays pending until the author accepts the extraction. */
internal class MotionExtractionAction(private val session: AnimationTimelineSession) {
    var available = false
    var request by mutableStateOf<Request?>(null)
        private set

    class Request(val revision: Int, val root: SceneObject?, current: AnimationAsset, plan: AnimationTrackImporter.Plan?) {
        val importing = plan != null
        val hasSceneMotion = (plan?.result ?: current).hasSceneMotion
        val hasBoneTracks = (plan?.imported ?: current.nodes).any { it.isMotionSource }
        val rig = root?.takeUnless { it.isRemoved || it.scene.isClosed }?.let {
            RootMotionExtraction(plan?.result ?: current, it, plan?.imported)
        }
        val choices = rig?.sources.orEmpty().associateWith { node ->
            root?.selfAddressOf(node)?.path?.joinToString(" / ")?.ifEmpty { node.name } ?: node.name
        }
    }

    fun open(imported: AnimationTrackImporter.Plan? = null) {
        if (session.document.readOnly) return
        session.timeline.isPlaying = false
        request = Request(session.document.revision, session.currentSceneRoot(), session.document.animation, imported)
    }

    fun close() { request = null }

    fun apply(source: SceneObject, options: RootMotionOptions) {
        val pending = request ?: return
        val document = session.document
        if (document.readOnly || pending.revision != document.revision || session.currentSceneRoot() !== pending.root)
            throw MotionExtractionException(MotionProblem.CHANGED)
        val result = checkNotNull(pending.rig).extract(source, options)
        document.edit(label = UndoLabel(animationKey(if (pending.importing) "motion_import" else "extract_motion"))) { result }
        session.timeline.clearSelection()
        session.sync()
        close()
    }
}

@Composable
internal fun MotionExtractionDialog(action: MotionExtractionAction) {
    val request = action.request ?: return
    val choices = request.choices
    var source by remember(request) { mutableStateOf(choices.keys.firstOrNull()) }
    var open by remember(request) { mutableStateOf(false) }
    var options by remember(request) { mutableStateOf(RootMotionOptions()) }
    var error by remember(request) { mutableStateOf<MotionProblem?>(null) }
    val title = animationText(if (request.importing) "motion_import" else "extract_motion")

    InspectorDialog("motion-extract", title, 340f, action::close) {
        Column(modifier = Modifier.size(100.percent, UiLength.Fit).gap(6.px)) {
            val node = source
            if (node != null) {
                FieldLabel(animationText("motion_source"), animationText("motion_source_hint"))
                UiDropdown("motion-source", choices.getValue(node), open, { open = it },
                    if (!open) emptyList() else choices.map { (item, path) ->
                        UiDropdownItem(path, mark = UiMenuParts.radio(item === node)) {
                            source = item
                            error = null
                        }
                    }, tags = listOf("motion-source"))
                AxisPicker("position", options.position) { options = options.copy(position = it); error = null }
                AxisPicker("rotation", options.rotation) { options = options.copy(rotation = it); error = null }
                BooleanField(animationText("motion_compensate"), null, options.compensate) {
                    options = options.copy(compensate = it)
                    error = null
                }
            }
            val problem = when {
                node == null -> MotionProblem.SOURCE
                options.position.isEmpty() && options.rotation.isEmpty() -> MotionProblem.NO_MOTION
                else -> error
            }
            Hint(animationText(when {
                node == null && !request.hasBoneTracks -> "motion_empty"
                problem != null -> "motion_error_${problem.name.lowercase()}"
                options.compensate -> "motion_compensate_hint"
                else -> "motion_copy_hint"
            }))
            if (request.hasSceneMotion && problem == null) Hint(animationText("motion_existing"))
            AnimationDialogActions(
                "motion-cancel", "motion-confirm", animationText(if (request.importing) "import_confirm" else "motion_confirm"),
                problem == null, action::close,
            ) {
                if (node != null) try {
                    action.apply(node, options)
                } catch (failure: MotionExtractionException) {
                    error = failure.problem
                }
            }
        }
    }
}

@Composable
private fun AxisPicker(property: String, selected: Set<Axis>, change: (Set<Axis>) -> Unit) {
    Row(tags = listOf("insp-input-row")) {
        Box(modifier = Modifier.size(0.px, UiLength.Fit).grow(1f)) {
            FieldLabel(animationText("import_channel_$property"), null)
        }
        for (axis in Axis.entries) {
            Pill(axis.name, axis in selected, id = "motion-$property-$axis") {
                change(if (axis in selected) selected - axis else selected + axis)
            }
        }
    }
}
