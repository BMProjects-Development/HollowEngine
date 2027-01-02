package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import com.mojang.blaze3d.systems.RenderSystem
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.editor.GizmoTarget
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.WorldPick
import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.history.UndoKeys
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.EmbeddedSceneDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.SceneWorldPreview
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.rememberSceneWorldPreview
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.pickWorldTarget
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animator.AnimatorColors
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.animationText
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.SceneMotionGizmoTarget
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animator.AnimatorStylesheet
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxPreviewState
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.vfxText
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.ClipExtractionDialog
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorButton
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.KeyInsertMenu
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineController
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineKeys
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.playbackText
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.PublishTimeline
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.TimelineColors
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.TimelineTarget
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.hasInspectableSelection
import ru.hollowhorizon.hollowengine.client.ui.inspector.PublishInspector
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSurface
import ru.hollowhorizon.hollowengine.common.utils.Color
import kotlin.time.Duration.Companion.milliseconds
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

private const val AutoSaveDelayMillis = 900L
private const val BONE_PICK_DRAG_THRESHOLD_SQ = 16f

private const val PlayIcon = Assets.Hollowengine.Textures.Gui.Icons.Timeline.PLAY_ID
private const val PauseIcon = Assets.Hollowengine.Textures.Gui.Icons.Timeline.PAUSE_ID
private const val RecordIcon = Assets.Hollowengine.Textures.Gui.Icons.Timeline.RECORD_ID
private const val KeyIcon = Assets.Hollowengine.Textures.Gui.Icons.Timeline.KEY_ADD_ID
private const val AnimIcon = Assets.Hollowengine.Textures.Gui.Icons.Timeline.FILM_ID
private const val RestartIcon = Assets.Hollowengine.Textures.Gui.Icons.Vfx.RESTART_ID
private const val FloorIcon = Assets.Hollowengine.Textures.Gui.Icons.Vfx.FLOOR_ID
private const val ShapeIcon = Assets.Hollowengine.Textures.Gui.Icons.Vfx.HANDLES_ID
private const val SkeletonIcon = Assets.Hollowengine.Textures.Gui.Icons.Rig.SKELETON_ID
private const val ColliderIcon = Assets.Hollowengine.Textures.Gui.Icons.Rig.COLLIDERS_ID

/**
 * Shared read/diagnostic banner rendered at the top of scene-based file editors (`.prefab`, `.vfx`, `.anim`).
 */
@Composable
internal fun SceneDiagnosticsBanner(
    error: String?,
    diagnostics: List<PrefabDiagnostic>,
    showDiagnostics: () -> Unit,
) {
    error?.let { message ->
        Text(
            Lang.Hollowengine.Gui.Ide.Objects.PREFAB_READ_FAILED.lang(message),
            modifier = Modifier.size(100.percent).padding(6.px).fontSize(10f).foreground(AnimatorColors.Muted),
        )
    }
    diagnostics.firstOrNull()?.let { issue ->
        InspectorButton(
            id = "scene-show-diagnostics",
            label = Lang.Hollowengine.Gui.Ide.Objects.PREFAB_DIAGNOSTICS.lang(diagnostics.size),
            modifier = Modifier.size(100.percent, 22.px).tooltipOnHover(issue.message),
            onClick = showDiagnostics,
        )
    }
}

/**
 * Unified Scene Editor for `.prefab` and `.vfx` files: shared 3D offscreen viewport, scene hierarchy,
 * component/node inspector, and contextual timeline & playback controls when a VFX clock is present.
 */
@Composable
internal fun SceneEditorPanel(file: HollowIdeOpenFile) {
    val (prefabDocument, vfxDocument, isVfxFile) = when (val doc = file.document) {
        is HollowIdeVfxDocument -> Triple(doc.prefabDocument, doc, true)
        is EmbeddedSceneDocument<*> -> Triple(doc.prefabDocument, remember(doc) { HollowIdeVfxDocument(doc.prefabDocument) }, false)
        is HollowIdePrefabDocument -> Triple(doc, remember(doc) { HollowIdeVfxDocument(doc) }, false)
        else -> return
    }
    val state = remember(prefabDocument) {
        prefabDocument.editorState {
            SceneEditorState(
                prefabDocument = prefabDocument,
                vfxDocument = vfxDocument,
                isVfxFile = isVfxFile,
                assetPath = file.path,
                onProjectFilesChanged = { HollowIdeOverlay.refreshProject() },
            )
        }
    }
    val title = file.path.substringAfterLast('/').substringBeforeLast('.')
    val source = "scene-${file.path}"
    val hasLivePreview = state.hasLivePreview

    LaunchedEffect(file.path) {
        if (state.root.isRemoved || state.root.scene.isClosed) return@LaunchedEffect
        state.preview.sync(vfxDocument, file.path)
        val embedded = file.document as? EmbeddedSceneDocument<*>
        if (embedded != null) {
            if (!state.animations.hasPrimary) {
                state.ui.checker = false
                val screen = state.root.children.firstOrNull { it.hasType<UiSurface>(true) }
                if (screen != null) state.ui.switch(SurfaceMode.UI, screen.address)
            }
            state.animations.bindPrimary(embedded)
        }
        state.animations.refreshOptions()
        if ((isVfxFile || embedded != null) && state.animations.activeOption == null && state.animations.options.isNotEmpty()) {
            state.animations.select(state.animations.options.first())
        }
    }

    LaunchedEffect(prefabDocument.revision, hasLivePreview, file.document.isModified) {
        file.updateDirty(file.document.isModified)
        if (isVfxFile && prefabDocument.isModified) {
            delay(AutoSaveDelayMillis.milliseconds)
            if (prefabDocument.isModified) file.save()
        }
    }

    LaunchedEffect(prefabDocument.configurationRevision, state.animations.document?.revision) {
        state.animations.session?.sync(prefabDocument.configurationRevision)
        val animDoc = state.animations.document ?: return@LaunchedEffect
        if (animDoc.isModified && state.animations.activeOption?.embedded != true) {
            delay(AutoSaveDelayMillis.milliseconds)
            state.animations.saveIfModified()
        }
    }

    DisposableEffect(prefabDocument) {
        onDispose {
            state.ui.close()
            state.animations.close()
            val preview = state.preview.detach()
            val material = state.materialPreview.detach()
            RenderSystem.recordRenderCall { material.use { preview.close() } }
        }
    }

    LaunchedEffect(state) {
        while (isActive) {
            withFrameNanos { frameNanos ->
                if (state.root.isRemoved || state.root.scene.isClosed) return@withFrameNanos
                state.preview.advanceCamera(frameNanos)
                state.frameIfNeeded()
                val activeSession = state.animations.session
                val activePlaying = activeSession?.timeline?.isPlaying ?: state.isPlaying
                state.preview.sync(vfxDocument, file.path)
                if (state.preview.previewRoot != null && state.hasLivePreview) {
                    state.playbackPreview.values.let { if (state.preview.data !== it) state.preview.data = it }
                    val delta = state.preview.deltaSinceLastFrame(frameNanos)
                    state.animations.stepPreview(if (state.gizmo.isBusy) 0f else delta)
                    if (activeSession == null && activePlaying && !state.gizmo.isBusy && delta > 0f)
                        state.preview.advanceBy(delta)
                }
                state.ui.update(frameNanos)
            }
        }
    }

    val participants = state.animations.participants
    val selected =
        state.selectedAddress?.takeIf { if (it.isExternal) it.owner in participants.actors else vfxDocument.node(it) != null }
    val activeSession = state.animations.session

    PublishInspector(
        source = source,
        key = listOf(
            selected,
            state.selectionRevision,
            state.selectionCleared,
            participants.actors,
            state.selectedComponent,
            prefabDocument.configurationRevision,
            prefabDocument.prefab.base,
            prefabDocument.diagnostics,
            hasLivePreview,
            state.animations.activeOption,
            state.animations.document?.revision,
            state.animations.playbackPick,
            state.animations.audioPickId,
            activeSession?.timeline?.selectedLane,
            state.animations.clipPickId,
            activeSession?.timeline?.hasInspectableSelection(),
        ),
    ) {
        sceneEditorInspectorTarget(state, title)
    }

    PublishScene(
        source = source,
        key = listOf(
            prefabDocument.treeRevision,
            state.selectionCleared,
            participants.actors,
            state.animations.document?.animation?.attachments,
            state.selectedAddress,
            state.selectedComponent,
            state.expanded.toList(),
            state.rootExpanded,
            hasLivePreview,
        ),
    ) {
        sceneEditorTreeTarget(state, title)
    }

    val currentPointer by rememberUpdatedState(LocalPointer.current)
    val emptyTimelineController = remember(file.path) { TimelineController(UndoHistory()) }
    PublishTimeline(
        source = source,
        key = listOf(
            file.path,
            state.animations.activeOption?.animId,
            state.animations.options.size,
            prefabDocument.readOnly
        ),
    ) {
        val session = state.animations.session
        if (session == null) {
            TimelineTarget(
                id = "scene-anim-${file.path}:none",
                controller = emptyTimelineController,
                readOnly = true,
                toolbarCenter = { SceneAnimationDropdown(state) },
                showTracks = false,
                emptyContent = { SceneNoAnimationTimelineBody() },
            )
        } else {
            TimelineTarget(
                id = "scene-anim-${file.path}:${state.animations.activeOption?.animId}",
                controller = session.timeline,
                readOnly = prefabDocument.readOnly || session.document.readOnly,
                recordable = true,
                toolbarCenter = { SceneAnimationDropdown(state) },
            )
        }
    }

    Column(
        tags = listOf("ide-file-panel"),
        modifier = Modifier.style(AnimatorStylesheet).background(AnimatorColors.Canvas).focusScope()
            .onKeyInput { input ->
                if (input.key == GLFW.GLFW_KEY_ESCAPE && state.ui.cancel()) {
                    input.consume()
                    return@onKeyInput
                }
                if (state.ui.mode == SurfaceMode.RESULT || input.repeat) return@onKeyInput
                val session = state.animations.session
                if (session != null && HollowKeys.INSERT_KEY.matches(input)) {
                    state.keyMenu = state.pointerMenuRect(currentPointer)
                    input.consume()
                } else if (session != null && TimelineKeys.handlePlayback(
                        session.timeline,
                        input.key,
                        input.modifiers
                    )
                ) {
                    input.consume()
                } else if (hasLivePreview && HollowKeys.PLAY.matches(input)) {
                    state.isPlaying = !state.isPlaying
                    input.consume()
                }
            },
    ) {
        SceneDiagnosticsBanner(
            error = vfxDocument.error ?: prefabDocument.error ?: state.preview.error,
            diagnostics = if (isVfxFile || state.animations.hasPrimary) prefabDocument.diagnostics else emptyList(),
            showDiagnostics = { state.selectNode(null) },
        )
        val embedded = state.animations.embedded
        LaunchedEffect(embedded?.pickingParticipant) {
            if (embedded?.pickingParticipant == true) state.ui.switch(SurfaceMode.WORLD)
        }
        val missing = embedded?.missingTargets.orEmpty()
        if (missing.isNotEmpty()) {
            Text(
                Lang.Hollowengine.Gui.SceneUi.MISSING_TARGETS.lang(missing.size, missing.first()),
                modifier = Modifier.size(100.percent).padding(6.px).fontSize(10f)
                    .foreground(AnimatorColors.Muted).tooltipOnHover(missing.joinToString("\n"))
            )
        }
        for (warning in embedded?.diagnostics.orEmpty() + listOfNotNull(participants.error)) {
            Text(
                warning,
                modifier = Modifier.size(100.percent).padding(6.px).fontSize(10f).foreground(AnimatorColors.Muted)
            )
        }
        Box(modifier = Modifier.size(100.percent, 0.px).grow(1f)) {
            Box(
                id = "scene-viewport-focus-${System.identityHashCode(state)}",
                modifier = Modifier.size(100.percent, 100.percent).focusScope(),
            ) {
                val stage = state.preview.previewRoot?.scene?.takeIf {
                    state.ui.showsStage && state.animations.embedded?.previewSpace != null && !it.isClosed
                }
                val world = stage?.let { rememberSceneWorldPreview(state.preview.viewport, it) }
                if (state.ui.mode.spatial) SceneViewport(state, selected, hasLivePreview, world)
                else SceneUiCanvas(state, world)
            }
            if (!state.ui.mode.spatial) SurfaceViewControls(state)
            SceneOverlayTools(state, hasLivePreview)
            KeyInsertMenu(
                state.keyMenu,
                onPick = { parts -> state.animations.keyPicked(state.selectedAddress, state.selectedComponent, parts) },
            ) {
                state.keyMenu = null
            }
            if (hasLivePreview && state.ui.mode == SurfaceMode.WORLD) ParticleCounter(state.preview)
        }
        if (!file.isRemote && !prefabDocument.readOnly) {
            val host = state.animations
            val path = host.activeOption?.filePath
            if (path != null && activeSession != null) {
                ClipExtractionDialog(activeSession, path, host)
            }
        }
        if (state.newAnimDialogOpen) {
            NewSceneAnimationDialog(state) { state.newAnimDialogOpen = false }
        }
    }
}

@Composable
internal fun SceneOverlayTools(state: SceneEditorState, hasLivePreview: Boolean) {
    val mode = state.ui.mode
    val hasTools = mode.spatial || mode == SurfaceMode.UI && hasLivePreview
    var toolbar by remember(state) { mutableStateOf(UiRect.Zero) }
    var rightEdgeStart by remember(state) { mutableFloatStateOf(Float.POSITIVE_INFINITY) }
    if (hasTools) SceneToolbar(state, hasLivePreview, Modifier.position(8.px, 8.px).onPlaced { toolbar = it })
    val wraps = hasTools && toolbar.x + toolbar.width + 6f > rightEdgeStart
    val top = if (wraps) toolbar.height + 14f else 8f
    Row(
        modifier = Modifier.align(UiAlign.END, UiAlign.START).margin(0.px, top.px, 8.px, 0.px)
            .gap(6.px).alignItems(vertical = UiAlign.START).onPlaced { rightEdgeStart = it.x }) {
        SceneSurfaceToolbar(state.ui)
        if (mode.spatial) ViewAxes(state.cameraTurn, Modifier.focusScope())
    }
}

@Composable
private fun SceneToolbar(state: SceneEditorState, hasLivePreview: Boolean, position: Modifier) {
    val preview = state.preview
    val timeline = state.animations.session?.timeline
    val playing = timeline?.isPlaying ?: state.isPlaying
    Row(tags = listOf("viewport-toolbar"), modifier = position) {
        if (hasLivePreview || timeline != null) {
            IconButton(
                icon = if (playing) PauseIcon else PlayIcon,
                tooltip = HollowKeys.PLAY.hint(vfxText(if (playing) "pause" else "play")),
                iconSize = 12f,
                active = playing,
            ) {
                if (timeline != null) timeline.isPlaying = !timeline.isPlaying
                else state.isPlaying = !state.isPlaying
            }
            if (timeline != null) {
                IconButton(
                    icon = RecordIcon,
                    tooltip = animationText("record_auto_key"),
                    iconSize = 12f,
                    active = timeline.isRecording,
                ) { timeline.isRecording = !timeline.isRecording }
            }
            IconButton(RestartIcon, playbackText("preview_reset"), iconSize = 12f) {
                state.playbackPreview.reset()
            }
            if (timeline != null) {
                IconButton(KeyIcon, HollowKeys.INSERT_KEY.hint(animationText("key_picked")), iconSize = 12f) {
                    state.animations.keyPicked(state.selectedAddress, state.selectedComponent)
                }
            }
        }
        if (!state.ui.mode.spatial) return@Row
        IconButton(
            Assets.Hollowengine.Textures.Gui.Icons.ZOOM_IN_ID, HollowKeys.VIEW_SELECTED.hint(Lang.Hollowengine.Gui.SceneUi.FOCUS.lang),
            iconSize = 12f
        ) { state.frameSelection() }
        IconButton(ShapeIcon, Lang.Hollowengine.Gui.Vfx.TOGGLE_SHAPE.lang, iconSize = 12f, active = preview.showShape) {
            preview.showShape = !preview.showShape
        }
        if (preview.viewport.hasPreviewFloor) {
            IconButton(FloorIcon, Lang.Hollowengine.Gui.Vfx.TOGGLE_FLOOR.lang, iconSize = 12f, active = preview.showFloor) {
                preview.showFloor = !preview.showFloor
            }
        }
        IconButton(
            SkeletonIcon,
            Lang.Hollowengine.Gui.RigEditor.TOGGLE_SKELETON.lang,
            iconSize = 12f,
            active = preview.showSkeleton,
        ) { preview.showSkeleton = !preview.showSkeleton }
        IconButton(
            ColliderIcon,
            Lang.Hollowengine.Gui.RigEditor.TOGGLE_COLLIDERS.lang,
            iconSize = 12f,
            active = preview.showColliders,
        ) { preview.showColliders = !preview.showColliders }
        GizmoToolbarButtons("scene-gizmo-${System.identityHashCode(state)}")
    }
}

@Composable
private fun SceneAnimationDropdown(state: SceneEditorState) {
    var animMenuOpen by remember { mutableStateOf(false) }
    val activeAnim = state.animations.activeOption
    val animItems = buildList {
        add(
            UiDropdownItem(
                label = Lang.Hollowengine.Gui.PrefabEditor.NO_ANIMATION.lang,
                mark = UiMenuParts.radio(activeAnim == null),
            ) { state.animations.select(null) },
        )
        for (option in state.animations.options) {
            add(
                UiDropdownItem(
                    label = option.label,
                    mark = UiMenuParts.radio(activeAnim?.animId == option.animId),
                ) { state.animations.select(option) },
            )
        }
        if (!state.prefabDocument.readOnly && state.assetPath.isNotBlank()) {
            add(
                UiDropdownItem(
                    label = "+ " + Lang.Hollowengine.Gui.PrefabEditor.NEW_ANIMATION.lang,
                    separatorBefore = true,
                ) { state.newAnimDialogOpen = true },
            )
        }
    }
    UiDropdown(
        id = "scene-anim-selector",
        label = activeAnim?.label ?: Lang.Hollowengine.Gui.PrefabEditor.NO_ANIMATION.lang,
        expanded = animMenuOpen,
        onExpandedChange = { animMenuOpen = it },
        items = animItems,
        icon = AnimIcon,
        tags = listOf("timeline-dropdown"),
    )
}

@Composable
private fun SceneNoAnimationTimelineBody() {
    Box(
        id = "scene-timeline-empty",
        modifier = Modifier.size(100.percent, 0.px).grow(1f).background(TimelineColors.Background),
    ) {
        Text(
            Lang.Hollowengine.Gui.PrefabEditor.NO_ANIMATION_TIMELINE_HINT.lang,
            modifier = Modifier.align(horizontal = UiAlign.CENTER, vertical = UiAlign.CENTER).fontSize(11f)
                .foreground(TimelineColors.Muted),
        )
    }
}

@Composable
private fun SceneViewport(
    state: SceneEditorState, selected: SceneAddress?, hasLivePreview: Boolean, world: SceneWorldPreview?,
) {
    val preview = state.preview
    SideEffect { world?.view?.bounds = state.viewportBounds }
    val prefabDoc = state.prefabDocument
    val vfxDoc = state.vfxDocument
    val session = state.gizmo
    val currentPointer by rememberUpdatedState(LocalPointer.current)
    var pressX by remember { mutableStateOf(0f) }
    var pressY by remember { mutableStateOf(0f) }
    var pressButton by remember { mutableStateOf(-1) }
    GizmoPointerWrap(session, state.viewportBounds, state.pointerX, state.pointerY)

    val activeSession = state.animations.session
    val picking = state.animations.embedded?.takeIf { it.pickingParticipant }
    fun pick(rect: UiRect, x: Float, y: Float): WorldPick? {
        val space = picking?.previewSpace ?: return null
        val participants = state.animations.participants
        return preview.viewport.pickWorldTarget(rect, x, y, space, picking.pickingSurface, participants.actors, participants.hiddenOriginals)
    }

    var hovered by remember(picking) { mutableStateOf<WorldPick?>(null) }
    val viewportId = "scene-viewport-${System.identityHashCode(state)}"
    val focus = LocalUiFocusRequester.current
    LaunchedEffect(picking) { if (picking != null) focus.request(viewportId) }
    val inViewport =
        selected?.let(state.preview::node)?.spatialScope === state.ui.viewAddress?.let(state.preview::node)?.childScope
    val sceneHost = if (inViewport) state.gizmoHost(selected) else null
    val target: () -> GizmoTarget? = {
        if (!inViewport || preview.viewportWidth <= 1f) null
        else {
            preview.captureProjector(session.projector)
            when {
                selected != null -> state.gizmoTarget(selected)
                activeSession != null && !state.selectionCleared && state.selectedComponent == null &&
                        state.animations.canMoveScene -> SceneMotionGizmoTarget(activeSession)

                else -> null
            }
        }
    }

    val gizmoKey = listOf(
        picking, hovered,
        preview.viewport.viewRevision,
        session.drawRevision,
        prefabDoc.revision,
        preview.revision,
        preview.time,
        preview.showShape,
        selected,
        state.selectedComponent,
        hasLivePreview,
        state.animations.document?.revision,
        activeSession?.timeline?.currentTime,
        activeSession?.timeline?.isRecording,
    )

    val sceneChanges = prefabDoc.root.scene.onChanged.observe()

    Box(
        id = viewportId,
        tags = listOf("ide-file-viewport"),
        modifier = Modifier.size(100.percent, 100.percent).clip().onPlaced { rect ->
            preview.viewportWidth = rect.width
            preview.viewportHeight = rect.height
            state.viewportBounds = rect
            world?.view?.bounds = rect
        }.input(hoverable = true, draggable = true)
            .cursor(if (picking != null) UiCursorShape.CROSSHAIR else UiCursorShape.HAND).focus().onKeyInput { input ->
            if (picking != null && input.key == GLFW.GLFW_KEY_ESCAPE) {
                picking.cancelInteraction()
                input.consume()
                return@onKeyInput
            }
            if (input.repeat) return@onKeyInput
            val idle = !session.isBusy
            if (idle && state.branchShortcut(input.key, input.modifiers, input.repeat)) {
                input.consume()
                return@onKeyInput
            }
            if (idle && activeSession != null && HollowKeys.INSERT_KEY.matches(input)) {
                state.keyMenu = state.pointerMenuRect(currentPointer)
                input.consume()
                return@onKeyInput
            }
            if (idle && activeSession != null && TimelineKeys.handlePlayback(
                    activeSession.timeline,
                    input.key,
                    input.modifiers
                )
            ) {
                input.consume()
                return@onKeyInput
            }
            preview.captureProjector(session.projector)
            val taken = idle && UndoKeys.handle(
                prefabDoc.history,
                input.key,
                input.modifiers,
            ) || idle && HollowKeys.VIEW_SELECTED.matches(input.key, input.modifiers) && state.frameSelection()
                || idle && state.cameraTurn.handleKey(input.key, input.modifiers) || session.key(
                target(),
                input.key,
                input.modifiers,
                state.pointerX,
                state.pointerY,
            )
            if (!session.isBusy) state.readout = null
            if (taken) input.consume()
        }.onPress { event ->
            state.pointerX = event.localX
            state.pointerY = event.localY
            state.readout = null
            pressX = event.localX
            pressY = event.localY
            pressButton = -1
            if (picking != null && event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                val rect = UiRect(0f, 0f, event.width, event.height)
                pick(rect, event.localX, event.localY)?.applyTo(picking)
                event.consume()
                return@onPress
            }
            preview.captureProjector(session.projector)
            if (session.press(target(), event.localX, event.localY, event.button, sceneHost)) {
                event.consume()
                return@onPress
            }
            pressButton = event.button
            state.beginCameraDrag(event, UiRect(0f, 0f, event.width, event.height))
        }.onDrag { event ->
            when {
                session.drag != null || session.customDrag != null -> {
                    preview.captureProjector(session.projector)
                    session.dragTo(event.localX, event.localY, event.modifiers)
                    state.readout = session.readout()
                }

                pressButton == -1 -> Unit
                else -> state.dragCamera(pressButton == GLFW.GLFW_MOUSE_BUTTON_RIGHT, event)
            }
            event.consume()
        }.onRelease { event ->
            val button = pressButton
            pressButton = -1
            val releasedGizmo = session.release()
            state.readout = null
            if (!releasedGizmo && button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                val dx = event.localX - pressX
                val dy = event.localY - pressY
                if (dx * dx + dy * dy <= BONE_PICK_DRAG_THRESHOLD_SQ) {
                    val displayRoot = state.viewportRoot ?: return@onRelease
                    val hits = preview.viewport.bonesAt(displayRoot, event.localX, event.localY)
                    val picked = if (hits.isEmpty()) {
                        null
                    } else {
                        val currentIdx = hits.indexOfFirst { state.displayAddress(it) == selected }
                        if (currentIdx >= 0 && hits.size > 1) hits[(currentIdx + 1) % hits.size] else hits.first()
                    }
                    if (picked != null) {
                        var ancestor = picked.parent
                        while (ancestor != null && ancestor !== displayRoot) {
                            state.revealNode(state.displayAddress(ancestor))
                            ancestor = ancestor.parent
                        }
                        val address = state.displayAddress(picked)
                        state.revealNode(if (address.isExternal) SceneAddress.scene(address.owner) else null)
                        state.selectNode(address)
                    } else {
                        state.selectNode(null)
                    }
                }
            }
        }.onHover { event ->
            state.pointerX = event.localX
            state.pointerY = event.localY
            if (picking != null) {
                hovered = pick(UiRect(0f, 0f, event.width, event.height), event.localX, event.localY)
                return@onHover
            }
            preview.captureProjector(session.projector)
            if (session.moveTo(event.localX, event.localY, event.modifiers)) {
                state.readout = session.readout()
            } else {
                session.hover(target(), event.localX, event.localY, sceneHost)
            }
        }.onExit {
            hovered = null
            session.clearHover()
        }.onScroll { event ->
            if (pressButton == -1 && !session.isBusy) state.zoomCamera(event, UiRect(0f, 0f, event.width, event.height))
            event.consume()
        }
            .drawBehind(key = "$world-${state.ui.viewAddress}-${preview.revision}-$sceneChanges-$hasLivePreview-${preview.showSkeleton}-${preview.showColliders}-${state.animations.document?.revision}-${activeSession?.timeline?.currentTime}-${session.drawRevision}") {
                state.viewportRoot?.let { root ->
                    preview.viewport.drawScene(
                        this,
                        externalVfxUpdate = hasLivePreview,
                        world = world
                    ) { root }
                }
            },
    ) {
        Box(
            modifier = Modifier.size(100.percent, 100.percent).inputTransparent().drawBehind(key = gizmoKey) {
                preview.captureProjector(session.projector)
                if (picking == null) session.draw(this, target(), sceneHost)
                else hovered?.draw(this, session)
            },
        )
        GizmoRotationHint(session, Modifier.align(UiAlign.START, UiAlign.END).margin(8.px))
        state.readout?.let { readout ->
            Text(
                readout.text,
                tags = listOf("vfx-gizmo-readout"),
                modifier = Modifier.position((readout.x + 10f).px, (readout.y - 20f).px).inputTransparent(),
            )
        }
    }
}

@Composable
private fun ParticleCounter(preview: VfxPreviewState) {
    if (preview.viewportHeight <= 0f) return
    Text(
        Lang.Hollowengine.Gui.Vfx.PARTICLES.lang + ": " + preview.liveParticles,
        modifier = Modifier.position(8.px, (preview.viewportHeight - 18f).px).padding(4.px, 1.px)
            .background(CounterBackground).borderRadius(3f).fontSize(9f).foreground(AnimatorColors.Muted)
            .inputTransparent(),
    )
}

private val CounterBackground = Color(0.06f, 0.07f, 0.08f, 0.7f)
