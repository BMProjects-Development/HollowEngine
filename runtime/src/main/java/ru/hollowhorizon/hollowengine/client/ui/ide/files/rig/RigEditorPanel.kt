package ru.hollowhorizon.hollowengine.client.ui.ide.files.rig

import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import ru.hollowhorizon.hollowengine.client.editor.GizmoTarget
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.models.internal.rig.*
import ru.hollowhorizon.hollowengine.client.models.internal.v2.poseChildren
import ru.hollowhorizon.hollowengine.client.models.internal.v2.walkPoseNodes
import ru.hollowhorizon.hollowengine.client.render.DebugSkeletonRenderer
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.GizmoToolbarButtons
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOpenFile
import ru.hollowhorizon.hollowengine.client.ui.ide.PublishScene
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeRigDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animator.AnimatorStylesheet
import ru.hollowhorizon.hollowengine.client.ui.inspector.PublishInspector
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import kotlin.time.Duration.Companion.milliseconds

private const val AutoSaveDelayMillis = 900L

private const val PhysicsIcon = "hollowengine:textures/gui/icons/timeline/play.svg"
private const val StopIcon = "hollowengine:textures/gui/icons/timeline/pause.svg"
private const val SkeletonIcon = "hollowengine:textures/gui/icons/rig/skeleton.svg"
private const val ColliderIcon = "hollowengine:textures/gui/icons/rig/colliders.svg"

/**
 * The editor for a `.rig` file.
 *
 * The bones go to the scene window and what hangs on the selected one to the inspector; the editor
 * itself is the preview, like the effect editor's.
 */
@Composable
internal fun RigEditorPanel(file: HollowIdeOpenFile) {
    val document = file.document as HollowIdeRigDocument
    val state = remember(document) { document.editorState { RigEditorState(document, file.path.toModelId()) } }
    val viewer = state.viewer
    val model by viewer.modelFlow.collectAsState()
    var preview by remember(document) { mutableStateOf<RigPreview?>(null) }

    LaunchedEffect(document.revision) {
        viewer.attachment.rig = document.rig
        file.updateDirty(document.isModified)
        if (!document.isModified) return@LaunchedEffect
        delay(AutoSaveDelayMillis.milliseconds)
        if (document.isModified && file.save() && !file.isRemote) publishRig(state.viewer.model, document.rig)
    }

    LaunchedEffect(preview, state.partSelection) {
        while (preview != null || state.partSelection != null) withFrameNanos { state.frame++ }
    }

    DisposableEffect(document) {
        onDispose {
            preview?.let(RigPreview::close)
            preview = null
        }
    }

    viewer.debugFill = { shapes ->
        if (state.showSkeleton) {
            val colors = boneColors(document.rig, viewer.attachment.scenePoseNodes.values)
            DebugSkeletonRenderer.fill(viewer.attachment, shapes, state.selected, colors::get)
        }
    }
    viewer.debugBackdrop = { lines -> lines.floor() }
    viewer.decalOverlay = { key -> state.partSelection.picksDecal(key) }
    viewer.debugDraw = { lines ->
        if (state.showSkeleton) {
            lines.ikOverlay(document.rig, viewer.attachment.scenePoseNodes.values, state.partSelection)
        }
        if (state.showColliders) {
            lines.colliders(previewColliders(document.rig, viewer.attachment.scenePoseNodes.values), state.partSelection)
            lines.soundAreas(document.rig, viewer.nodes, state.partSelection)
            lines.decalShapes(document.rig, viewer.nodes, state.partSelection)
            RigOverlays.all.forEach { it.draw(viewer.attachment, lines, state.selected) }
            preview?.draw(lines)
        }
    }

    val bones = remember(model) { viewer.nodes.flatMap { node -> node.walkPoseNodes().map(SceneObject::poseName) } }

    PublishInspector(source = "rig-${file.path}", key = Triple(state.selected, state.selectedPart, bones)) {
        rigInspectorTarget(document, state, bones)
    }

    PublishScene(
        source = "rig-${file.path}",
        key = listOf(
            document.revision, model, state.selected, state.expanded.toList(), state.rootExpanded,
            viewer.nodeVisibilityRevision,
        ),
    ) {
        rigSceneTarget(document, state, file.path.substringAfterLast('/').substringBeforeLast('.'))
    }

    Column(
        tags = listOf("ide-file-panel"),
        modifier = Modifier.style(AnimatorStylesheet).focusScope(),
    ) {
        Box(mode = UiBoxMode.STACK, modifier = Modifier.size(100.percent, 0.px).grow(1f)) {
            RigViewport(document, state, preview)
            Toolbar(document, state, preview) { preview = preview.toggled(viewer) }
        }
    }
}

@Composable
private fun Toolbar(
    document: HollowIdeRigDocument,
    state: RigEditorState,
    preview: RigPreview?,
    onPhysics: () -> Unit,
) {
    val viewer = state.viewer
    Row(tags = listOf("viewport-toolbar"), modifier = Modifier.position(8.px, 8.px)) {
        IconButton(SkeletonIcon, rigText("toggle_skeleton"), iconSize = 12f, active = state.showSkeleton) {
            state.showSkeleton = !state.showSkeleton
        }
        IconButton(ColliderIcon, rigText("toggle_colliders"), iconSize = 12f, active = state.showColliders) {
            state.showColliders = !state.showColliders
        }
        if (state.partSelection != null) GizmoToolbarButtons("rig-gizmo-${System.identityHashCode(state)}")
        if (RigPreviews.isAvailable) {
            IconButton(
                icon = if (preview == null) PhysicsIcon else StopIcon,
                tooltip = rigText(if (preview == null) "start_physics" else "stop_physics"),
                iconSize = 12f,
                active = preview != null,
                onClick = onPhysics,
            )
        }
        GenerateButton(document, viewer)
    }
}

/** One button for every way to fill in the rig, each named with its own icon in the menu it opens. */
@Composable
private fun GenerateButton(document: HollowIdeRigDocument, viewer: ModelViewerState) {
    val generators = RigGenerators.all
    if (generators.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    var anchor by remember { mutableStateOf(UiRect.Zero) }
    IconButton(RigGenerators.DEFAULT_ICON, rigText("generate"), iconSize = 12f, active = open, modifier = Modifier.onPlaced { anchor = it }) { open = !open }
    if (!open) return
    ContextMenu(
        id = "rig-generate-menu",
        anchorBounds = anchor,
        items = generators.map { entry ->
            UiDropdownItem(entry.titleKey.lang, mark = UiMenuParts.icon(entry.icon)) {
                viewer.attachment.ensureReady()
                val attachment = viewer.attachment
                val source = RigGenerationSource(attachment.model, attachment.scenePoseNodes.values)
                document.edit(label = UndoLabel(entry.titleKey)) { entry.generator.generate(source, it) }
            }
        },
        onExpandedChange = { if (!it) open = false },
    )
}

/**
 * What the editor is looking at, as opposed to what it is editing.
 */
internal class RigEditorState(private val document: RigEditing, modelId: String) {
    // The floor drawn in the preview is the reference, so the flat grid behind the model goes.
    val viewer = ModelViewerState(modelId).apply {
        showGrid = false
        selection = { selectedFrame()?.values?.translation }
    }

    /** The selected bone, or null for the model itself. */
    var selected by mutableStateOf<String?>(null)
        private set

    /** The selected part on [selected], if any. */
    var selectedPart by mutableStateOf<String?>(null)
        private set

    var showSkeleton by mutableStateOf(true)
    var showColliders by mutableStateOf(true)

    /** Which bones are open in the scene window, kept here so they survive switching files. */
    val expanded = mutableStateListOf<String>()
    var rootExpanded by mutableStateOf(true)

    val gizmo = RigPartGizmo()

    /** Turns the preview to a view picked on its axes or by the numpad. */
    val cameraTurn = OrbitCameraTurn(viewer)

    /** Ticks every frame while something in the preview moves on its own, to redraw the gizmo over it. */
    var frame by mutableStateOf(0L)

    /** Where the pointer last was over the preview: where a transform from the keyboard starts. */
    var pointerX = 0f
        private set
    var pointerY = 0f
        private set

    /** Where the preview is on the surface, for a menu opened at the pointer. */
    internal var viewportBounds = UiRect.Zero

    /** The pointer as a point on the surface, which a popup anchors to. */
    fun pointerOnSurface(): UiRect = UiRect(viewportBounds.x + pointerX, viewportBounds.y + pointerY, 0f, 0f)

    /** Set by a press the gizmo took, so the click that follows does not change the selection. */
    internal var swallowClick = false

    val partSelection: RigPartSelection? get() = selectedPart?.let { RigPartSelection(selected, it) }

    /** Selects [bone] and [part] on it; a transform or a drag under way stays where it got to. */
    fun select(bone: String?, part: String? = null) {
        gizmo.session.settle()
        selected = bone
        selectedPart = part ?: when {
            bone == null -> null
            document.rig.bone(bone)?.origin != null -> BONE_ORIGIN_PART
            else -> BONE_POSE_PART
        }
        bone?.let(::reveal)
        if (part != null) {
            rootExpanded = true
            if (bone != null && bone !in expanded) expanded += bone
        }
    }

    /** Opens the bones above [bone] in the scene window, so a bone picked in the preview shows there too. */
    private fun reveal(bone: String) {
        val path = viewer.nodes.firstNotNullOfOrNull { root -> pathTo(root, bone) } ?: return
        rootExpanded = true
        path.dropLast(1).forEach { name -> if (name !in expanded) expanded += name }
    }

    private fun pathTo(node: SceneObject, bone: String): List<String>? {
        if (node.poseName == bone) return listOf(node.poseName)
        return node.poseChildren.firstNotNullOfOrNull { child -> pathTo(child, bone) }?.let { listOf(node.poseName) + it }
    }

    fun pointer(x: Float, y: Float) {
        pointerX = x
        pointerY = y
    }

    /** The selected part as the gizmo moves it, or null when there is none it can move. */
    fun gizmoTarget(): GizmoTarget? = selectedFrame()?.let { RigPartTarget(document, it) }

    /** The selected part where it is now in the preview, or null when none is selected, it is gone or has no gizmo. */
    fun selectedFrame(): RigGizmoFrame? {
        val selection = partSelection ?: return null
        if (selection.id == BONE_POSE_PART) {
            val bone = selection.bone ?: return null
            val node =
                viewer.nodes.firstNotNullOfOrNull { root -> root.walkPoseNodes().firstOrNull { it.poseName == bone } } ?: return null
            return BonePoseFrame(bone, node, document.rig.bone(bone)?.pose)
        }
        if (selection.id == BONE_ORIGIN_PART) {
            val bone = selection.bone ?: return null
            val origin = document.rig.bone(bone)?.origin ?: return null
            return BoneOriginFrame(bone, origin, holderMatrix(viewer.nodes, origin.parent) ?: return null)
        }
        val spec = document.rig.holder(selection.bone).attachment(selection.id) ?: return null
        val holder = holderMatrix(viewer.nodes, selection.bone) ?: return null
        return gizmoFrame(selection, spec, holder)
    }
}

private fun RigPreview?.toggled(viewer: ModelViewerState): RigPreview? {
    if (this != null) {
        viewer.instance.animator.remove(RigPreviewLayer.ID)
        close()
        return null
    }

    val started = RigPreviews.create() ?: return null
    viewer.instance.animator.add(RigPreviewLayer(started))
    return started
}

internal fun rigText(name: String): String = "hollowengine.gui.rig_editor.$name".lang

internal fun String.toModelId(): String = substringAfter("assets/").replaceFirst("/", ":").removeSuffix(".rig")
