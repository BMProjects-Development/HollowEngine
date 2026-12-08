package ru.hollowhorizon.hollowengine.client.ui.ide.files.montage

import androidx.compose.runtime.*
import com.mojang.blaze3d.systems.RenderSystem
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.editor.*
import ru.hollowhorizon.hollowengine.client.history.UndoKeys
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AuthoredAnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animator.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimationDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.PrefabOpEditor
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animator.AnimatorColors
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animator.AnimatorStylesheet
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.SceneNodeEyeButton
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.expandScenePathAncestors
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.scenePathNodeId
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.KeyInsertMenu
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.SegmentLane
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineKeys
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PREVIEW_RESET_ICON
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PlaybackPreview
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.playbackText
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.PublishTimeline
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.TimelineTarget
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.hasInspectableSelection
import ru.hollowhorizon.hollowengine.client.ui.inspector.PublishInspector
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.animation.AnimationAssets
import ru.hollowhorizon.hollowengine.common.animation.AnimationNla
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.LayerBlendMode
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import kotlin.time.Duration.Companion.milliseconds

private const val AutoSaveDelayMillis = 900L
private const val BONE_PICK_DRAG_THRESHOLD_SQ = 16f

private const val PlayIcon = "hollowengine:textures/gui/icons/timeline/play.svg"
private const val PauseIcon = "hollowengine:textures/gui/icons/timeline/pause.svg"
private const val RecordIcon = "hollowengine:textures/gui/icons/timeline/record.svg"
private const val SkeletonIcon = "hollowengine:textures/gui/icons/rig/skeleton.svg"
private const val ColliderIcon = "hollowengine:textures/gui/icons/rig/colliders.svg"
private const val KeyIcon = "hollowengine:textures/gui/icons/timeline/key_add.svg"
private const val ImportIcon = "hollowengine:textures/gui/icons/vfx/add.svg"

/**
 * The editor for a `.montage` file.
 */
@Composable
internal fun MontageEditorPanel(file: HollowIdeOpenFile) {
    val document = file.document as HollowIdeAnimationDocument
    val state = remember(document) { document.editorState { MontageEditorState(document, file.path) } }
    val session = state.session
    val viewer = state.viewer
    val model by viewer.modelFlow.collectAsState()

    LaunchedEffect(document.revision, model) {
        file.updateDirty(document.isModified)
        state.syncModel()
        state.frameIfNeeded(model)
        session.sync(model)
        if (!document.isModified) return@LaunchedEffect
        delay(AutoSaveDelayMillis.milliseconds)
        if (document.isModified && file.save() && !file.isRemote) state.publish()
    }

    DisposableEffect(state) {
        onDispose {
            RenderSystem.recordRenderCall { state.close() }
        }
    }

    LaunchedEffect(document) {
        var last = 0L
        while (isActive) {
            withFrameNanos { now ->
                val delta = if (last == 0L) 0f else ((now - last) / 1e9f).coerceIn(0f, 0.1f)
                last = now
                viewer.viewport.advanceCamera(now)
                if (session.timeline.isPlaying) session.timeline.onUpdate(delta)
                state.frame++
            }
        }
    }

    val selectedEntry = state.selectedComponent?.let { session.componentEntry(it) }
    val selectedNode = state.nodeAt(state.selectedPath)
    viewer.viewport.showSkeleton = state.showSkeleton
    viewer.viewport.showColliders = state.showColliders
    viewer.viewport.selectedNode = { selectedNode }
    viewer.viewport.selectedComponentId = {
        selectedEntry?.takeIf { it.spec is Sound || it.spec is Decal }?.key?.id
    }
    viewer.decalOverlay = { key ->
        val entry = selectedEntry
        val decal = entry?.spec as? Decal
        val expectedBone = entry?.key?.boneName().orEmpty()
        decal != null && key == "$expectedBone/${entry.key.id}"
    }

    LaunchedEffect(state.selectedPath, state.selectedComponent) {
        if (state.pick is MontagePick.Playback || state.pick is MontagePick.Clip) {
            session.timeline.selectSegment(null, null)
        }
        state.sceneLane = null
    }

    LaunchedEffect(state.selectedPath, state.selectedComponent, document.revision) {
        if (state.selectedPath.isEmpty() && state.selectedComponent == null && state.sceneLane != null) return@LaunchedEffect
        val path = state.selectedPath
        val components = session.componentEntries().filter { it.key.path == path }.map { it.key }
        val activeComponent = state.selectedComponent?.takeIf { key -> components.any { it == key } }
        session.select(path, components, selectedComponent = activeComponent)
    }

    val bones = remember(model, document.revision) {
        MontageClipCatalog.collectAnimatableNodeNames(viewer.mount.sceneRoot)
    }
    val timelineHasSelection = session.timeline.hasInspectableSelection()
    PublishInspector(
        source = "montage-${file.path}",
        key = listOf(
            state.pick,
            state.selectedPath,
            state.selectedComponent,
            bones,
            timelineHasSelection,
            document.revision
        ),
    ) {
        if (timelineHasSelection) null else montageInspectorTarget(document, state, bones)
    }

    PublishScene(
        source = "montage-${file.path}",
        key = listOf(
            document.revision,
            model,
            state.selectedPath,
            state.selectedComponent,
            state.sceneLane,
            state.expanded.toList(),
            state.rootExpanded,
            viewer.nodeVisibilityRevision,
        ),
    ) {
        montageSceneTarget(state, file.path)
    }

    val readOnly = document.readOnly

    PublishTimeline(source = "montage-${file.path}", key = "${file.path}:$readOnly") {
        TimelineTarget(
            id = "montage-${file.path}",
            controller = session.timeline,
            refresh = if (readOnly) ({}) else session::commit,
            recordable = !readOnly,
            readOnly = readOnly,
        )
    }

    val gizmo = state.gizmo
    val gizmoHost = remember(state) { MontageSceneGizmoHost(state) }
    val gizmoTarget: () -> GizmoTarget? = {
        val node = state.nodeAt(state.selectedPath)
        if (
            readOnly ||
            node == null ||
            node === viewer.mount.sceneRoot ||
            state.selectedPath.isEmpty() ||
            SceneConstraintSolver.hasEffectiveConstraint(node) ||
            viewer.viewport.viewportWidth <= 1f
        ) {
            null
        } else {
            viewer.viewport.captureProjector(gizmo.projector)
            MontageBoneGizmoTarget(session, node)
        }
    }
    val currentPointer by rememberUpdatedState(LocalPointer.current)
    val cameraTurn = remember(viewer) { OrbitCameraTurn(viewer) }
    var pressX by remember(viewer) { mutableStateOf(0f) }
    var pressY by remember(viewer) { mutableStateOf(0f) }
    var pressButton by remember(viewer) { mutableStateOf(-1) }

    Column(
        tags = listOf("ide-file-panel"),
        modifier = Modifier.style(AnimatorStylesheet).background(AnimatorColors.Canvas).focusScope()
            .onKeyInput { input ->
                val keying = !readOnly && !input.repeat && HollowKeys.INSERT_KEY.matches(input)
                if (keying) {
                    state.keyMenu = state.pointerMenuRect(currentPointer)
                    input.consume()
                } else if (!input.repeat && TimelineKeys.handlePlayback(session.timeline, input.key, input.modifiers)) {
                    input.consume()
                }
            },
    ) {
        document.error?.let { message ->
            Text(
                montageText("broken_file") + " " + message,
                modifier = Modifier.size(100.percent).padding(6.px).fontSize(10f).foreground(AnimatorColors.Muted),
            )
        }
        Box(
            id = "montage-viewport-${file.path}",
            tags = listOf("ide-file-viewport"),
            mode = UiBoxMode.STACK,
            modifier = Modifier.size(100.percent, 0.px).grow(1f).clip()
                .onPlaced { rect ->
                    state.viewportRect = rect
                    viewer.viewport.viewportWidth = rect.width
                    viewer.viewport.viewportHeight = rect.height
                }
                .input(hoverable = true, draggable = true)
                .cursor(UiCursorShape.HAND)
                .focus()
                .onKeyInput { input ->
                    if (input.repeat) return@onKeyInput
                    if (!readOnly && !gizmo.isBusy && HollowKeys.INSERT_KEY.matches(input)) {
                        state.keyMenu = state.pointerMenuRect(currentPointer)
                        input.consume()
                        return@onKeyInput
                    }
                    val idle = !gizmo.isBusy
                    viewer.viewport.captureProjector(gizmo.projector)
                    val taken = (!readOnly && idle && UndoKeys.handle(
                        document.history,
                        input.key,
                        input.modifiers,
                    )) || idle && cameraTurn.handleKey(input.key, input.modifiers) || (!readOnly && gizmo.key(
                        gizmoTarget(),
                        input.key,
                        input.modifiers,
                        state.pointerX,
                        state.pointerY,
                    ))
                    if (!gizmo.isBusy) state.readout = null
                    if (taken) input.consume()
                }
                .onPress { event ->
                    state.pointerX = event.localX
                    state.pointerY = event.localY
                    state.readout = null
                    pressX = event.localX
                    pressY = event.localY
                    pressButton = event.button
                    if (!readOnly) {
                        viewer.viewport.captureProjector(gizmo.projector)
                        if (gizmo.press(gizmoTarget(), event.localX, event.localY, event.button, gizmoHost)) {
                            event.consume()
                            return@onPress
                        }
                    }
                    viewer.viewport.beginCameraDrag()
                }
                .onDrag { event ->
                    when {
                        gizmo.drag != null || gizmo.customDrag != null -> {
                            viewer.viewport.captureProjector(gizmo.projector)
                            gizmo.dragTo(event.localX, event.localY, event.modifiers)
                            state.readout = gizmo.readout()
                        }

                        event.button == GLFW.GLFW_MOUSE_BUTTON_RIGHT -> {
                            viewer.viewport.pan(event.dragTotalX, event.dragTotalY)
                        }

                        else -> {
                            viewer.viewport.orbit(event.dragTotalX, event.dragTotalY)
                        }
                    }
                    event.consume()
                }
                .onRelease { event ->
                    val releasedGizmo = gizmo.release()
                    state.readout = null
                    if (!releasedGizmo && pressButton == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                        val dx = event.localX - pressX
                        val dy = event.localY - pressY
                        if (dx * dx + dy * dy <= BONE_PICK_DRAG_THRESHOLD_SQ) {
                            val hits = viewer.bonesAt(event.localX, event.localY)
                            val picked = if (hits.isEmpty()) {
                                null
                            } else {
                                val current = state.nodeAt(state.selectedPath)
                                val currentIdx = hits.indexOfFirst { it === current }
                                if (currentIdx >= 0 && hits.size > 1) hits[(currentIdx + 1) % hits.size] else hits.first()
                            }
                            val path = picked?.let { PrefabOpEditor.relativePath(viewer.mount.sceneRoot, it) }.orEmpty()
                            state.pick = null
                            state.select(path, null)
                        }
                    }
                    pressButton = -1
                }
                .onHover { event ->
                    state.pointerX = event.localX
                    state.pointerY = event.localY
                    if (!readOnly) {
                        viewer.viewport.captureProjector(gizmo.projector)
                        if (gizmo.moveTo(event.localX, event.localY, event.modifiers)) {
                            state.readout = gizmo.readout()
                        } else {
                            gizmo.hover(gizmoTarget(), event.localX, event.localY, gizmoHost)
                        }
                    }
                }
                .onExit {
                    gizmo.clearHover()
                }
                .onScroll { event ->
                    viewer.zoomBy(event.scrollY)
                    event.consume()
                }
                .drawBehind(
                    key = listOf(
                        viewer.viewport.viewRevision,
                        document.revision,
                        state.frame,
                        model,
                        viewer.nodeVisibilityRevision,
                    ),
                ) {
                    viewer.draw(this)
                },
        ) {
            GizmoPointerWrap(gizmo, state.viewportRect, state.pointerX, state.pointerY)
            val gizmoKey = listOf(
                viewer.viewport.viewRevision,
                gizmo.drawRevision,
                document.revision,
                state.frame,
                state.selectedPath,
                state.selectedComponent,
                state.showColliders,
                session.timeline.isRecording,
                readOnly,
            )
            Box(
                modifier = Modifier.size(100.percent, 100.percent).inputTransparent().drawBehind(key = gizmoKey) {
                    if (!readOnly) {
                        viewer.viewport.captureProjector(gizmo.projector)
                        gizmo.draw(this, gizmoTarget(), gizmoHost)
                    }
                },
            )
            ViewAxes(cameraTurn, Modifier.align(UiAlign.END, UiAlign.START).margin(8.px).focusScope())
            GizmoRotationHint(gizmo, Modifier.align(UiAlign.START, UiAlign.END).margin(8.px))
            Toolbar(state)
            if (!readOnly) {
                KeyInsertMenu(
                    state.keyMenu,
                    onPick = { parts -> session.keyPicked(state.selectedPath, state.selectedComponent, parts) }) {
                    state.keyMenu = null
                }
            }
            state.readout?.let { readout ->
                Text(
                    readout.text,
                    tags = listOf("vfx-gizmo-readout"),
                    modifier = Modifier.position((readout.x + 10f).px, (readout.y - 20f).px).inputTransparent(),
                )
            }
            if (document.montage.previewTarget.isBlank()) Text(
                montageText("no_preview_model"),
                modifier = Modifier.position(8.px, 32.px).fontSize(10f).foreground(AnimatorColors.Muted)
                    .inputTransparent(),
            )
        }
        if (state.importDialogOpen) {
            MontageTrackImportDialog(state) { state.importDialogOpen = false }
        }
    }
}

@Composable
private fun Toolbar(state: MontageEditorState) {
    val timeline = state.session.timeline
    val readOnly = state.document.readOnly
    Row(tags = listOf("viewport-toolbar"), modifier = Modifier.position(8.px, 8.px)) {
        IconButton(
            icon = if (timeline.isPlaying) PauseIcon else PlayIcon,
            tooltip = HollowKeys.PLAY.hint(montageText(if (timeline.isPlaying) "pause" else "play")),
            iconSize = 12f,
            active = timeline.isPlaying,
        ) { timeline.isPlaying = !timeline.isPlaying }
        if (!readOnly) {
            IconButton(
                icon = RecordIcon,
                tooltip = montageText("record_auto_key"),
                iconSize = 12f,
                active = timeline.isRecording,
            ) { timeline.isRecording = !timeline.isRecording }
        }
        IconButton(PREVIEW_RESET_ICON, playbackText("preview_reset"), iconSize = 12f) { state.preview.reset() }
        if (!readOnly) {
            IconButton(KeyIcon, HollowKeys.INSERT_KEY.hint(montageText("key_picked")), iconSize = 12f) {
                state.session.keyPicked(state.selectedPath, state.selectedComponent)
            }
            IconButton(
                icon = ImportIcon,
                tooltip = montageText("import_tracks"),
                iconSize = 12f,
                active = state.importDialogOpen,
            ) { state.importDialogOpen = true }
        }
        IconButton(
            SkeletonIcon,
            "hollowengine.gui.rig_editor.toggle_skeleton".lang,
            iconSize = 12f,
            active = state.showSkeleton
        ) {
            state.showSkeleton = !state.showSkeleton
        }
        IconButton(
            ColliderIcon,
            "hollowengine.gui.rig_editor.toggle_colliders".lang,
            iconSize = 12f,
            active = state.showColliders
        ) {
            state.showColliders = !state.showColliders
        }
        if (!readOnly) {
            GizmoToolbarButtons("montage-gizmo-${System.identityHashCode(state)}")
        }
    }
}

/**
 * What the montage editor is looking at: the preview model viewer, scene selection, timeline, and picked segment.
 */
internal class MontageEditorState(val document: HollowIdeAnimationDocument, val path: String) {
    val title: String = HollowIdeVirtualSubfiles.displayName(path).substringBeforeLast('.')

    /** The clips, the events or the sections, when the scene picked them in place of a node; null otherwise. */
    var sceneLane by mutableStateOf<String?>(null)

    /** Where the insert-key menu is open, at the pointer over the preview; null while it is closed. */
    var keyMenu by mutableStateOf<UiRect?>(null)

    var importDialogOpen by mutableStateOf(false)

    var viewportRect: UiRect = UiRect.Zero
    var pointerX: Float = Float.NaN
    var pointerY: Float = Float.NaN
    var readout by mutableStateOf<GizmoReadout?>(null)
    val gizmo = GizmoSession(GizmoProjector(), GizmoSnapping.MODEL)
    private var framedModel: String? = null

    var selectedPath by mutableStateOf<List<ScenePathSegment>>(emptyList())
        private set

    var selectedComponent by mutableStateOf<MontageComponentKey?>(null)
        private set

    val expanded = mutableStateSetOf<String>()
    var rootExpanded by mutableStateOf(true)
    var showSkeleton by mutableStateOf(true)
    var showColliders by mutableStateOf(true)

    val selectedBoneName: String? get() = selectedPath.lastOrNull()?.name

    val session = MontageTimelineSession(
        document,
        selfIdProvider = { montageId(path) }) { viewer.mount.sceneRoot }.also { session ->
        session.onPick = { pick ->
            this.pick = pick
            if (pick is MontagePick.Component) select(pick.key.path, pick.key)
        }
    }

    /** The data the preview plays the montage with, in place of an entity, which its sections' rules read. */
    val preview = PlaybackPreview().also { preview ->
        val context = AnimatorEvaluationContext()
        session.playback.condition = { source ->
            context.data = preview.values
            AnimatorExpressionEvaluator.condition(source, context)
        }
        preview.onReset = {
            viewer.resetPreviewScene()
            session.timeline.applyCurrentTime(0f)
        }
    }

    /** The block or marker picked on the timeline, which the inspector shows instead of the scene's pick. */
    var pick by mutableStateOf<MontagePick?>(null)

    private var previewTarget: String = document.montage.previewTarget

    var viewer by mutableStateOf(viewerFor(previewTarget))
        private set

    /** Ticks every frame, so what is drawn over the preview follows the playhead. */
    var frame by mutableStateOf(0L)

    fun select(path: List<ScenePathSegment>, component: MontageComponentKey? = null) {
        gizmo.settle()
        selectedPath = path
        selectedComponent = component
        sceneLane = null
        if (path.isNotEmpty()) revealPath(path)
    }

    /** Expands the root and all parent nodes leading to [path] so the selection is visible in the scene tree. */
    fun revealPath(path: List<ScenePathSegment>) {
        rootExpanded = true
        expandScenePathAncestors(path, expanded, NodePrefix)
    }

    fun frameIfNeeded(model: Any?) {
        if (model == null || framedModel == previewTarget) return
        if (viewer.frame()) framedModel = previewTarget
    }

    fun close() {
        gizmo.cancel()
        viewer.close()
    }

    fun nodeAt(path: List<ScenePathSegment>): SceneObject? {
        val root = viewer.mount.sceneRoot
        if (root.isRemoved) return null
        return if (path.isEmpty()) root else root.resolveRelative(path)?.takeUnless { it.isRemoved }
    }

    fun componentLabelFor(key: MontageComponentKey): String =
        session.componentEntry(key)?.let { componentLabel(it.spec) } ?: key.id.toString()

    fun pointerMenuRect(pointer: UiPointer = UiPointer.Unknown): UiRect {
        if (pointer.isKnown) return UiRect(pointer.x, pointer.y, 0f, 0f)
        val x = if (pointerX.isFinite()) viewportRect.x + pointerX else viewportRect.x + viewportRect.width * 0.5f
        val y = if (pointerY.isFinite()) viewportRect.y + pointerY else viewportRect.y + viewportRect.height * 0.5f
        return UiRect(x, y, 0f, 0f)
    }

    /** Builds the preview again when the animation names another model to show it on. */
    fun syncModel() {
        val wanted = document.montage.previewTarget
        if (wanted == previewTarget) return
        val previous = viewer
        previewTarget = wanted
        framedModel = null
        gizmo.cancel()
        viewer = viewerFor(wanted)
        RenderSystem.recordRenderCall { previous.close() }
    }

    /** Hands the saved animation to both sides, so what plays it in the world plays it as it is now. */
    fun publish() {
        AnimationAssets.put(montageId(path), document.montage)
    }

    private fun viewerFor(model: String): ModelViewerState = ModelViewerState(model).also { viewer ->
        viewer.animator.add(PreviewLayer())
        viewer.effectClock = { session.timeline.currentTime }
        viewer.playsSounds = true
        viewer.effectEmitting = { owner, bindingId, seconds ->
            val targetPath = viewer.mount.sceneRoot.selfAddressOf(owner)?.importedPath
            val sceneOp = document.montage.sceneOps.firstOrNull { entry ->
                val op = entry.op as? PrefabOp.SetComponent ?: return@firstOrNull false
                op.id == bindingId && (targetPath == null || op.path == targetPath)
            }
            sceneOp?.isActive(seconds) ?: true
        }
    }

    /** Plays the animation where the playhead is, and lays what it holds over the scene. */
    private inner class PreviewLayer : AnimationLayer {
        override val id: String = "anim-preview"
        override val priority: Int = 200
        override val blendMode: LayerBlendMode = LayerBlendMode.Override

        override fun sample(target: PoseTarget, context: AnimatorEvaluationContext): LayerPose {
            val animation = session.withHeldMontage(document.montage)
            val time = session.timeline.currentTime.coerceIn(0f, animation.duration)
            AnimationNla.collectMoments(animation, time, 1f, target, context.isClientSide, context.animations)
            return LayerPose(
                AuthoredAnimationClip("preview", animation).samplePose(
                    target,
                    time,
                    target.poseNodesByIndex.keys
                )
            )
        }
    }
}

private const val ClipsItem = "montage-clips"
private const val EventsItem = "montage-events"
private const val SectionsItem = "montage-sections"
private const val NodePrefix = "node:"
private const val CompPrefix = "comp:"
private val VirtualItems = setOf(ClipsItem, EventsItem, SectionsItem)
private const val ClipsIcon = "hollowengine:textures/gui/icons/timeline/film.svg"
private const val EventsIcon = "hollowengine:textures/gui/icons/timeline/key_add.svg"
private const val SectionsIcon = "hollowengine:textures/gui/icons/loops.svg"

/**
 * The scene of the montage: the clips, events, sections, and the preview model's scene nodes and components.
 */
private fun montageSceneTarget(state: MontageEditorState, filePath: String): SceneTarget {
    val session = state.session
    val root = state.viewer.mount.sceneRoot
    val entriesByPath = session.componentEntries().groupBy { it.key.path }
    val nodeById = HashMap<String, Pair<SceneObject, List<ScenePathSegment>>>()
    val compById = HashMap<String, MontageComponentEntry>()
    val items = ArrayList<UiTreeItem<Any?>>()

    fun laneItem(id: String, label: String, icon: String) = UiTreeItem<Any?>(
        id = id, label = label, depth = 0, payload = null, icon = icon,
        hasChildren = false, expanded = false,
        selected = state.sceneLane == id,
    )

    items += laneItem(ClipsItem, montageText("group_clips"), ClipsIcon)
    items += laneItem(EventsItem, montageText("group_events"), EventsIcon)
    items += laneItem(SectionsItem, playbackText("sections"), SectionsIcon)

    fun appendNode(node: SceneObject, path: List<ScenePathSegment>, label: String, depth: Int) {
        if (node.isRemoved) return
        val id = scenePathNodeId(path, NodePrefix)
        nodeById[id] = node to path
        val children = node.physicalChildren.filter { !it.isRemoved && !it.isSynthetic && it.isPersistent }
        val components = entriesByPath[path].orEmpty()
        val hasChildren = children.isNotEmpty() || components.isNotEmpty()
        val open = if (path.isEmpty()) state.rootExpanded else id in state.expanded
        val isSelected = state.sceneLane == null && state.selectedComponent == null && state.selectedPath == path
        items += UiTreeItem(
            id = id, label = label, depth = depth, payload = node,
            icon = if (path.isEmpty()) PartIcons.MODEL else WorldObjectParts.nodeIcon(node),
            hasChildren = hasChildren,
            expanded = open, selected = isSelected,
            tags = if (node.localVisible) emptyList() else listOf("scene-node-hidden"),
        )
        if (!open) return
        components.forEach { entry ->
            val compId = "$CompPrefix${entry.key.storageKey()}"
            compById[compId] = entry
            items += UiTreeItem(
                id = compId, label = componentLabel(entry.spec),
                depth = depth + 1, payload = entry, icon = componentIcon(entry.spec),
                hasChildren = false, expanded = false,
                selected = state.sceneLane == null && state.selectedComponent == entry.key,
            )
        }
        children.forEach { child ->
            val childPath = path + ScenePathSegment(child.name, child.importedOccurrence ?: 1)
            appendNode(child, childPath, WorldObjectParts.nodeLabel(child), depth + 1)
        }
    }

    if (!root.isRemoved) {
        appendNode(root, emptyList(), state.title, 0)
    }

    fun pickLane(id: String, lane: SegmentLane) {
        state.sceneLane = id
        session.selectLane(lane)
    }

    return SceneTarget(
        id = "montage-scene-$filePath",
        items = items,
        onSelect = { id ->
            when (id) {
                ClipsItem -> pickLane(id, session.clipLane)
                EventsItem -> pickLane(id, session.playback.eventLane)
                SectionsItem -> pickLane(id, session.playback.sectionLane)
                else -> compById[id]?.let { entry ->
                    state.pick = null
                    state.select(entry.key.path, entry.key)
                } ?: nodeById[id]?.let { (_, path) ->
                    state.pick = null
                    state.select(path, null)
                }
            }
        },
        onToggle = { id ->
            when (id) {
                "${NodePrefix}root" -> state.rootExpanded = !state.rootExpanded
                in nodeById -> if (!state.expanded.add(id)) state.expanded.remove(id)
            }
        },
        menu = menu@{ id ->
            if (state.document.readOnly) return@menu emptyList()

            when (id) {
                ClipsItem -> buildClipContextMenu(session, session.timeline.currentTime, null)
                EventsItem -> listOf(UiDropdownItem(playbackText("add_event")) { session.playback.addEvent(session.timeline.currentTime) })
                SectionsItem -> listOf(UiDropdownItem(playbackText("add_section")) { session.playback.addSection(session.timeline.currentTime) })
                else -> null
            }?.let { return@menu it }

            buildList list@ {
                compById[id]?.let { entry ->
                    if (entry.owned) {
                        add(
                            UiDropdownItem(
                                montageText("remove_attachment"),
                                mark = UiMenuParts.icon(PartIcons.REMOVE)
                            ) {
                                session.removeComponent(entry.key)
                                if (state.selectedComponent == entry.key) state.select(entry.key.path, null)
                            })
                    }
                }
                nodeById[id]?.let { (node, path) ->
                    if (node.modelSource == null) {
                        addAll(buildClipContextMenu(session, session.timeline.currentTime, null, path))
                    }
                    val choices = sceneComponentChoices(node, syncOnly = false)
                    if (choices.isNotEmpty()) {
                        add(
                            UiDropdownItem(
                                "hollowengine.gui.rig_editor.attach".lang,
                                mark = UiMenuParts.icon(PartIcons.ADD),
                                children = choices.map { spec ->
                                    UiDropdownItem(
                                        componentLabel(spec),
                                        mark = UiMenuParts.icon(componentIcon(spec))
                                    ) {
                                        session.addComponent(path, spec)?.let { key ->
                                            state.select(path, key)
                                        }
                                    }
                                },
                            )
                        )
                    }
                }
            }
        },
        rowTail = { item ->
            val node = nodeById[item.id]?.first?.takeUnless { it.isRemoved } ?: return@SceneTarget
            SceneNodeEyeButton("montage-eye-${item.id}", node.localVisible) {
                if (!node.isRemoved) state.viewer.toggleNodeVisibility(node)
            }
        },
        history = state.document.history,
    )
}

/** The id a montage file goes by in scripts and animators: `<namespace>:montages/<name>`. */
internal fun montageId(path: String): String =
    path.substringAfter("assets/").replaceFirst("/", ":").removeSuffix(".anim").removeSuffix(".montage")

internal fun montageKey(name: String): String = "hollowengine.gui.montage_editor.$name"

internal fun montageText(name: String): String = montageKey(name).lang
