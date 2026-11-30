package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import com.mojang.blaze3d.systems.RenderSystem
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.editor.GizmoSettings
import ru.hollowhorizon.hollowengine.client.editor.GizmoTarget
import ru.hollowhorizon.hollowengine.client.history.UndoKeys
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animator.AnimatorColors
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animator.AnimatorStylesheet
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxPreviewState
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.vfxText
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.KeyInsertMenu
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineKeys
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.playbackText
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.PublishTimeline
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.TimelineTarget
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.hasInspectableSelection
import ru.hollowhorizon.hollowengine.client.ui.inspector.PublishInspector
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.widgets.IconButton
import ru.hollowhorizon.hollowengine.client.ui.widgets.ViewAxes
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.PrefabDiagnostic
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import kotlin.time.Duration.Companion.milliseconds

private const val AutoSaveDelayMillis = 900L
private const val BONE_PICK_DRAG_THRESHOLD_SQ = 16f

private const val PlayIcon = "hollowengine:textures/gui/icons/timeline/play.svg"
private const val PauseIcon = "hollowengine:textures/gui/icons/timeline/pause.svg"
private const val RestartIcon = "hollowengine:textures/gui/icons/vfx/restart.svg"
private const val FloorIcon = "hollowengine:textures/gui/icons/vfx/floor.svg"
private const val ShapeIcon = "hollowengine:textures/gui/icons/vfx/handles.svg"
private const val SkeletonIcon = "hollowengine:textures/gui/icons/rig/skeleton.svg"
private const val ColliderIcon = "hollowengine:textures/gui/icons/rig/colliders.svg"

/**
 * Shared read/diagnostic banner rendered at the top of scene-based file editors (`.prefab`, `.vfx`, `.montage`).
 */
@Composable
internal fun SceneDiagnosticsBanner(
    error: String?,
    diagnostics: List<PrefabDiagnostic> = emptyList(),
) {
    error?.let { message ->
        Text(
            "hollowengine.gui.ide.objects.prefab_read_failed".lang(message),
            modifier = Modifier.size(100.percent).padding(6.px).fontSize(10f).foreground(AnimatorColors.Muted),
        )
    }
    for (issue in diagnostics) {
        Text(
            if (issue.prefabId == "<editor>") issue.message else "${issue.prefabId}: ${issue.message}",
            modifier = Modifier.size(100.percent).padding(6.px).fontSize(10f).foreground(AnimatorColors.Muted),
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
        is HollowIdePrefabDocument -> Triple(doc, remember(doc) { HollowIdeVfxDocument(doc) }, false)
        else -> return
    }
    val state = remember(prefabDocument) {
        prefabDocument.editorState { SceneEditorState(prefabDocument, vfxDocument, isVfxFile) }
    }
    val title = file.path.substringAfterLast('/').substringBeforeLast('.')
    val source = "scene-${file.path}"
    val hasTimeline = state.hasVfxTimeline

    LaunchedEffect(prefabDocument.revision, hasTimeline) {
        file.updateDirty(prefabDocument.isModified)
        if (hasTimeline) state.session.sync()
        if (isVfxFile && prefabDocument.isModified) {
            delay(AutoSaveDelayMillis.milliseconds)
            if (prefabDocument.isModified) file.save()
        }
    }

    DisposableEffect(prefabDocument) {
        onDispose {
            RenderSystem.recordRenderCall {
                state.preview.close()
                state.materialPreview.close()
            }
        }
    }

    LaunchedEffect(state) {
        while (isActive) {
            withFrameNanos { frameNanos ->
                state.preview.advanceCamera(frameNanos)
                state.frameIfNeeded()
                if (state.hasVfxTimeline) {
                    val rebuilt = state.preview.sync(vfxDocument, file.path)
                    state.playbackPreview.values.let { if (state.preview.data !== it) state.preview.data = it }
                    val sought = state.preview.applyPendingSeek()
                    val delta = state.preview.deltaSinceLastFrame(frameNanos)
                    if (state.session.timeline.isPlaying && delta > 0f) state.preview.advanceBy(delta)
                    if (rebuilt || state.session.timeline.isPlaying && !sought) {
                        state.session.timeline.followPlayhead(state.preview.timelineTime)
                    }
                }
            }
        }
    }

    val selected = state.selectedAddress?.takeIf { vfxDocument.node(it) != null }
    val timelineHasSelection = hasTimeline && state.session.timeline.hasInspectableSelection()
    val playbackPick = if (hasTimeline) state.playbackPick else null

    PublishInspector(
        source = source,
        key = listOf(
            selected,
            state.selectedComponent,
            timelineHasSelection,
            playbackPick,
            prefabDocument.revision,
            prefabDocument.prefab.base,
            prefabDocument.diagnostics,
            hasTimeline,
        ),
    ) {
        sceneEditorInspectorTarget(state, title)
    }

    PublishScene(
        source = source,
        key = listOf(
            prefabDocument.revision,
            state.selectedAddress,
            state.selectedComponent,
            state.selectedLane,
            state.expanded.toList(),
            state.rootExpanded,
            hasTimeline,
        ),
    ) {
        sceneEditorTreeTarget(state, title)
    }

    if (hasTimeline) {
        PublishTimeline(source = source, key = file.path) {
            TimelineTarget(
                id = source,
                controller = state.session.timeline,
                refresh = {
                    state.session.commit()
                    state.session.applyListing()
                },
                recordable = true,
            )
        }
    }

    Column(
        tags = listOf("ide-file-panel"),
        modifier = Modifier.style(AnimatorStylesheet).background(AnimatorColors.Canvas).focusScope()
            .onKeyInput { input ->
                if (!input.repeat && hasTimeline && TimelineKeys.handlePlayback(
                        state.session.timeline, input.key, input.modifiers
                    )
                ) {
                    input.consume()
                }
            },
    ) {
        SceneDiagnosticsBanner(
            error = vfxDocument.error ?: prefabDocument.error,
            diagnostics = if (isVfxFile) prefabDocument.diagnostics else emptyList(),
        )
        Box(mode = UiBoxMode.STACK, modifier = Modifier.size(100.percent, 0.px).grow(1f)) {
            Box(
                id = "scene-viewport-focus-${System.identityHashCode(state)}",
                modifier = Modifier.size(100.percent, 100.percent).focusScope(),
            ) {
                SceneViewport(state, selected, hasTimeline)
            }
            SceneToolbar(state, hasTimeline)
            if (hasTimeline) ParticleCounter(state.preview)
        }
    }
}

@Composable
private fun SceneToolbar(state: SceneEditorState, hasTimeline: Boolean) {
    val timeline = state.session.timeline
    val preview = state.preview
    Row(tags = listOf("viewport-toolbar"), modifier = Modifier.position(8.px, 8.px)) {
        if (hasTimeline) {
            IconButton(
                icon = if (timeline.isPlaying) PauseIcon else PlayIcon,
                tooltip = HollowKeys.PLAY.hint(vfxText(if (timeline.isPlaying) "pause" else "play")),
                iconSize = 12f,
                active = timeline.isPlaying,
            ) { timeline.isPlaying = !timeline.isPlaying }
            IconButton(RestartIcon, playbackText("preview_reset"), iconSize = 12f) {
                state.playbackPreview.reset()
            }
        }
        IconButton(ShapeIcon, vfxText("toggle_shape"), iconSize = 12f, active = preview.showShape) {
            preview.showShape = !preview.showShape
        }
        IconButton(FloorIcon, vfxText("toggle_floor"), iconSize = 12f, active = preview.showFloor) {
            preview.showFloor = !preview.showFloor
        }
        IconButton(
            SkeletonIcon,
            "hollowengine.gui.rig_editor.toggle_skeleton".lang,
            iconSize = 12f,
            active = preview.showSkeleton,
        ) { preview.showSkeleton = !preview.showSkeleton }
        IconButton(
            ColliderIcon,
            "hollowengine.gui.rig_editor.toggle_colliders".lang,
            iconSize = 12f,
            active = preview.showColliders,
        ) { preview.showColliders = !preview.showColliders }
        GizmoToolbarButtons("scene-gizmo-${System.identityHashCode(state)}")
    }
}

@Composable
private fun SceneViewport(state: SceneEditorState, selected: SceneAddress?, hasTimeline: Boolean) {
    val preview = state.preview
    val prefabDoc = state.prefabDocument
    val vfxDoc = state.vfxDocument
    val session = state.gizmo
    var pressX by remember { mutableStateOf(0f) }
    var pressY by remember { mutableStateOf(0f) }
    var pressButton by remember { mutableStateOf(-1) }
    GizmoPointerWrap(session, state.viewportBounds, state.pointerX, state.pointerY)

    val sceneHost = state.gizmoHost(selected)
    val target: () -> GizmoTarget? = {
        val selectedNode = selected?.let(vfxDoc::node)
        if (selected == null || selectedNode == null || selectedNode === state.root || preview.viewportWidth <= 1f) {
            null
        } else {
            preview.captureProjector(session.projector)
            if (hasTimeline) {
                val displayNode = preview.node(selected)
                VfxNodeTarget(
                    vfxDoc,
                    state,
                    selected,
                    if (displayNode == null) state.root else preview.displayRoot(state.root),
                    displayNode ?: selectedNode,
                    VfxBranch.nodeTransform(displayNode ?: selectedNode),
                )
            } else {
                SceneObjectGizmoTarget(prefabDoc, selectedNode)
            }
        }
    }

    val gizmoKey = listOf(
        preview.viewport.viewRevision,
        session.drawRevision,
        prefabDoc.revision,
        preview.revision,
        preview.time,
        preview.showShape,
        selected,
        state.selectedComponent,
        hasTimeline,
        state.session.timeline.isRecording,
    )

    Box(
        id = "scene-viewport-${System.identityHashCode(state)}",
        tags = listOf("ide-file-viewport"),
        mode = UiBoxMode.STACK,
        modifier = Modifier.size(100.percent, 100.percent).clip().onPlaced { rect ->
            preview.viewportWidth = rect.width
            preview.viewportHeight = rect.height
            state.viewportBounds = rect
        }.input(hoverable = true, draggable = true).cursor(UiCursorShape.HAND).focus().onKeyInput { input ->
            if (input.repeat) return@onKeyInput
            if (hasTimeline && selected != null && !session.isBusy && HollowKeys.INSERT_KEY.matches(input)) {
                val bounds = state.viewportBounds
                state.keyMenu = UiRect(bounds.x + state.pointerX, bounds.y + state.pointerY, 0f, 0f)
                input.consume()
                return@onKeyInput
            }
            val idle = !session.isBusy
            preview.captureProjector(session.projector)
            val taken = idle && UndoKeys.handle(
                prefabDoc.history,
                input.key,
                input.modifiers,
            ) || idle && state.cameraTurn.handleKey(input.key, input.modifiers) || session.key(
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
            pressButton = event.button
            preview.captureProjector(session.projector)
            if (session.press(target(), event.localX, event.localY, event.button, state.gizmoHost(selected))) {
                event.consume()
                return@onPress
            }
            preview.beginCameraDrag()
        }.onDrag { event ->
            when {
                session.drag != null || session.customDrag != null -> {
                    preview.captureProjector(session.projector)
                    session.dragTo(event.localX, event.localY, event.modifiers)
                    state.readout = session.readout()
                }

                event.button == GLFW.GLFW_MOUSE_BUTTON_RIGHT -> preview.pan(event.dragTotalX, event.dragTotalY)
                else -> preview.orbit(event.dragTotalX, event.dragTotalY)
            }
            event.consume()
        }.onRelease { event ->
            val releasedGizmo = session.release()
            state.readout = null
            if (!releasedGizmo && pressButton == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                val dx = event.localX - pressX
                val dy = event.localY - pressY
                if (dx * dx + dy * dy <= BONE_PICK_DRAG_THRESHOLD_SQ) {
                    val displayRoot = if (hasTimeline) preview.displayRoot(state.root) else state.root
                    val hits = preview.viewport.bonesAt(displayRoot, event.localX, event.localY)
                    val picked = if (hits.isEmpty()) {
                        null
                    } else {
                        val currentIdx = hits.indexOfFirst { it.address == selected }
                        if (currentIdx >= 0 && hits.size > 1) hits[(currentIdx + 1) % hits.size] else hits.first()
                    }
                    if (picked != null) {
                        var ancestor = picked.parent
                        while (ancestor != null && ancestor !== displayRoot) {
                            state.revealNode(ancestor.address)
                            ancestor = ancestor.parent
                        }
                        state.revealNode(null)
                        state.selectNode(picked.address)
                    } else {
                        state.selectNode(null)
                    }
                }
            }
            pressButton = -1
        }.onHover { event ->
            state.pointerX = event.localX
            state.pointerY = event.localY
            preview.captureProjector(session.projector)
            if (session.moveTo(event.localX, event.localY, event.modifiers)) {
                state.readout = session.readout()
            } else {
                session.hover(target(), event.localX, event.localY, state.gizmoHost(selected))
            }
        }.onExit {
            session.clearHover()
        }.onScroll { event ->
            preview.zoom(event.scrollY)
            event.consume()
        }
            .drawBehind(key = "${preview.revision}-${prefabDoc.root.scene.revision}-$hasTimeline-${preview.showSkeleton}-${preview.showColliders}") {
                val displayRoot = if (hasTimeline) preview.displayRoot(state.root) else state.root
                preview.drawScene(this, displayRoot, renderVfxEffect = hasTimeline)
            },
    ) {
        Box(
            modifier = Modifier.size(100.percent, 100.percent).inputTransparent().drawBehind(key = gizmoKey) {
                    preview.captureProjector(session.projector)
                    session.draw(this, target(), sceneHost)
                },
        )
        ViewAxes(state.cameraTurn, Modifier.align(UiAlign.END, UiAlign.START).margin(8.px).focusScope())
        GizmoRotationHint(session, Modifier.align(UiAlign.START, UiAlign.END).margin(8.px))
        KeyInsertMenu(state.keyMenu, onPick = { parts -> selected?.let { state.session.insertKeys(it, parts) } }) {
            state.keyMenu = null
        }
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
        vfxText("particles") + ": " + preview.liveParticles,
        modifier = Modifier.position(8.px, (preview.viewportHeight - 18f).px).padding(4.px, 1.px)
            .background(CounterBackground).borderRadius(3f).fontSize(9f).foreground(AnimatorColors.Muted)
            .inputTransparent(),
    )
}

private val CounterBackground = UiColor(0.06f, 0.07f, 0.08f, 0.7f)
