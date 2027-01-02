package ru.hollowhorizon.hollowengine.client.ui.ide.panels

import androidx.compose.runtime.*
import kotlinx.coroutines.isActive
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClipConverter
import ru.hollowhorizon.hollowengine.client.scene.SceneAnimationPlayback
import ru.hollowhorizon.hollowengine.client.models.internal.v2.poseChildren
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimationDocument
import ru.hollowhorizon.hollowengine.common.scene.PrefabOpEditor
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animator.AnimatorColors
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animator.AnimatorStylesheet
import ru.hollowhorizon.hollowengine.client.ui.ide.files.bytes
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.AnimationTimelineSession
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.SceneNodeEyeButton
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.expandSceneNodeAncestors
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxIcons
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineController
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.TimelineKeys
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.PublishTimeline
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.TimelineColors
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.TimelineTarget
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.animation.AnimationFormat
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

private const val BONE_PICK_DRAG_THRESHOLD_SQ = 16f
private const val ModelRootId = "model-root"

private fun String.toModelId(): String = substringAfter("assets/").replaceFirst("/", ":")

/**
 * IDE dock panel for model files: rounded offscreen 3D viewport with camera axes & compact
 * display toolbar, integrated with shared Scene, Inspector, and read-only Timeline dock panels.
 */
@Composable
internal fun ModelEditorPanel(path: String) {
    val state = remember(path) { ModelEditorState(path, path.toModelId()) }
    val viewer = state.viewer
    val info = viewer.collectInfo()
    val loaded = info.value.model
    val activeSession = state.activeSession

    LaunchedEffect(info.value, path) {
        if (state.selectedNode?.isRemoved == true) state.selectNode(null)
        if (!state.framed && loaded !== AssetModel.EMPTY) state.framed = viewer.frame()
        state.refreshClips(loaded)
    }

    LaunchedEffect(state) {
        var last = 0L
        while (isActive) {
            withFrameNanos { now ->
                val delta = if (last == 0L) 0f else ((now - last) / 1e9f).coerceIn(0f, 0.1f)
                last = now
                viewer.viewport.advanceCamera(now)
                val session = state.activeSession
                val animPlaying = session != null && session.timeline.isPlaying
                if (animPlaying) session.timeline.onUpdate(delta)
                state.evaluatePreview()
                if (animPlaying || viewer.autoRotate) state.frame++
            }
        }
    }

    DisposableEffect(state) {
        onDispose { state.close() }
    }

    viewer.viewport.showSkeleton = state.showSkeleton
    viewer.viewport.showColliders = state.showColliders
    viewer.viewport.selectedNode = { state.selectedNode }

    PublishScene(
        source = "model-$path",
        key = listOf(
            path,
            loaded,
            state.selectedNode,
            state.expanded.toList(),
            state.rootExpanded,
            viewer.nodeVisibilityRevision,
        ),
    ) {
        modelSceneTarget(state, path)
    }

    PublishInspector(
        source = "model-$path",
        key = state.selectedNode,
    ) {
        modelInspectorTarget(state, path, info)
    }

    PublishTimeline(
        source = "model-$path",
        key = listOf(path, state.activeClipName, state.activeSession),
    ) {
        val session = state.activeSession
        if (session == null) {
            TimelineTarget(
                id = "model-timeline-$path:none",
                controller = state.emptyTimeline,
                readOnly = true,
                toolbarCenter = { ModelAnimationDropdown(state, info.value) },
                showTracks = false,
                emptyContent = { ModelNoAnimationTimelineBody() },
            )
        } else {
            TimelineTarget(
                id = "model-timeline-$path:${state.activeClipName}:${state.clipRevision}",
                controller = session.timeline,
                readOnly = true,
                toolbarCenter = { ModelAnimationDropdown(state, info.value) },
            )
        }
    }

    val cameraTurn = remember(viewer) { OrbitCameraTurn(viewer) }
    var pressX by remember(viewer) { mutableStateOf(0f) }
    var pressY by remember(viewer) { mutableStateOf(0f) }
    var pressButton by remember(viewer) { mutableStateOf(-1) }

    Column(
        tags = listOf("ide-file-panel"),
        modifier = Modifier.style(AnimatorStylesheet).background(AnimatorColors.Canvas).focusScope()
            .onKeyInput { input ->
                val session = state.activeSession ?: return@onKeyInput
                if (!input.repeat && TimelineKeys.handlePlayback(session.timeline, input.key, input.modifiers)) {
                    input.consume()
                }
            },
    ) {
        Box(
            id = "model-viewport-$path",
            tags = listOf("ide-file-viewport"),
            modifier = Modifier.size(100.percent, 0.px).grow(1f).clip().onPlaced { rect ->
                    viewer.viewport.viewportWidth = rect.width
                    viewer.viewport.viewportHeight = rect.height
                }.input(hoverable = true, draggable = true).cursor(UiCursorShape.HAND).focus().onKeyInput { input ->
                    if (input.repeat) return@onKeyInput
                    val session = state.activeSession
                    if (session != null && TimelineKeys.handlePlayback(session.timeline, input.key, input.modifiers)) {
                        input.consume()
                        return@onKeyInput
                    }
                    if (cameraTurn.handleKey(input.key, input.modifiers)) input.consume()
                }.onPress { event ->
                    pressX = event.localX
                    pressY = event.localY
                    pressButton = event.button
                    viewer.viewport.beginCameraDrag()
                }.onDrag { event ->
                    if (event.button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
                        viewer.viewport.pan(event.dragTotalX, event.dragTotalY)
                    } else {
                        viewer.viewport.orbit(event.dragTotalX, event.dragTotalY)
                    }
                    event.consume()
                }.onRelease { event ->
                    if (pressButton == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                        val dx = event.localX - pressX
                        val dy = event.localY - pressY
                        if (dx * dx + dy * dy <= BONE_PICK_DRAG_THRESHOLD_SQ) {
                            val hits = viewer.bonesAt(event.localX, event.localY)
                            val picked = if (hits.isEmpty()) {
                                null
                            } else {
                                val currentIdx = hits.indexOfFirst { it === state.selectedNode }
                                if (currentIdx >= 0 && hits.size > 1) hits[(currentIdx + 1) % hits.size] else hits.first()
                            }
                            state.selectNode(picked)
                        }
                    }
                    pressButton = -1
                }.onScroll { event ->
                    viewer.zoomBy(event.scrollY)
                    event.consume()
                }.drawBehind(
                    key = listOf(
                        viewer.viewport.viewRevision,
                        state.frame,
                        loaded,
                        viewer.nodeVisibilityRevision,
                        state.selectedNode,
                        state.showSkeleton,
                        state.showColliders,
                        state.activeClipName,
                        activeSession?.timeline?.currentTime,
                    ),
                ) {
                    viewer.viewport.drawScene(this, viewer.mount.sceneRoot, externalVfxUpdate = activeSession != null)
                },
        ) {
            ModelViewportToolbar(state, path)
            ViewAxes(
                cameraTurn,
                Modifier.align(UiAlign.END, UiAlign.START).margin(8.px).focusScope(),
            )
        }
    }
}

private class ModelEditorState(val path: String, val modelId: String) {
    val title: String = HollowIdeVirtualSubfiles.displayName(path).substringBeforeLast('.')
    val viewer = ModelViewerState(modelId)
    private val playback = SceneAnimationPlayback()
    val emptyTimeline = TimelineController(UndoHistory())
    val expanded = mutableStateSetOf<String>()

    var rootExpanded by mutableStateOf(true)
    var selectedNode by mutableStateOf<SceneObject?>(null)
    var showSkeleton by mutableStateOf(false)
    var showColliders by mutableStateOf(false)
    var activeClipName by mutableStateOf<String?>(null)
    var clipRevision by mutableIntStateOf(0)
        private set
    var frame by mutableStateOf(0L)
    var framed = false

    private val sessionCache = mutableStateMapOf<String, AnimationTimelineSession>()

    val activeSession: AnimationTimelineSession?
        get() = activeClipName?.let { sessionCache[it] }

    fun refreshClips(loaded: AssetModel) {
        val name = activeClipName
        val previous = activeSession
        sessionCache.clear()
        if (name == null) return
        clipRevision++
        selectAnimation(viewer.animations.firstOrNull { it.name == name }, loaded)
        activeSession?.let { next ->
            next.timeline.applyCurrentTime((previous?.time ?: 0f).coerceAtMost(next.document.animation.duration))
            next.timeline.isPlaying = previous?.timeline?.isPlaying == true
        }
    }

    fun selectAnimation(clip: AnimationClip?, loaded: AssetModel?) {
        if (clip == null) {
            activeSession?.timeline?.isPlaying = false
            activeClipName = null
            return
        }
        val session = sessionCache.getOrPut(clip.name) {
            val asset = AnimationClipConverter.toAnimationAsset(clip, loaded, previewTarget = modelId)
            val doc = HollowIdeAnimationDocument(AnimationFormat.write(asset), locked = true)
            AnimationTimelineSession(doc) { viewer.mount.sceneRoot }.also { created ->
                created.sync(loaded)
            }
        }
        activeClipName = clip.name
        session.sync(loaded)
        selectedNode?.let { node ->
            val nodePath = PrefabOpEditor.relativePath(viewer.mount.sceneRoot, node)
            session.listing.select(nodePath, emptyList(), selectedComponent = null)
        }
    }

    fun selectNode(node: SceneObject?) {
        selectedNode = node
        if (node != null) {
            rootExpanded = true
            expandSceneNodeAncestors(node, expanded, ::modelTreeNodeIdOrNull)
        }
        val session = activeSession ?: return
        val nodePath = node?.let { PrefabOpEditor.relativePath(viewer.mount.sceneRoot, it) }.orEmpty()
        session.listing.select(nodePath, emptyList(), selectedComponent = null)
    }

    fun evaluatePreview() {
        val session = activeSession
        val clip = session?.let { viewer.animations.firstOrNull { it.name == activeClipName } }
        if (clip == null) {
            playback.close()
            return
        }
        playback.seek(viewer.mount.sceneRoot, clip, session.time)
    }

    fun close() {
        playback.close()
        sessionCache.clear()
        selectedNode = null
        viewer.retire()
    }
}

private fun modelTreeNodeIdOrNull(node: SceneObject): String? = node.modelSource?.let { "node:${it.index}" }

private fun modelTreeNodeId(node: SceneObject): String = modelTreeNodeIdOrNull(node) ?: "node:${node.address}"

@Composable
private fun ModelViewportToolbar(state: ModelEditorState, path: String) {
    val viewer = state.viewer
    val session = state.activeSession
    Row(tags = listOf("viewport-toolbar"), modifier = Modifier.position(8.px, 8.px)) {
        if (session != null) {
            val playing = session.timeline.isPlaying
            IconButton(
                icon = if (playing) Assets.Hollowengine.Textures.Gui.Icons.Timeline.PAUSE_ID else Assets.Hollowengine.Textures.Gui.Icons.Timeline.PLAY_ID,
                tooltip = HollowKeys.PLAY.hint(modelText(if (playing) "pause" else "play")),
                iconSize = 12f,
                active = playing,
            ) { session.timeline.isPlaying = !playing }
        }
        IconButton(
            icon = Assets.Hollowengine.Textures.Gui.Icons.Vfx.FLOOR_ID,
            tooltip = Lang.Hollowengine.Gui.ModelEditor.TOGGLE_GRID.lang,
            iconSize = 12f,
            active = viewer.showGrid,
        ) { viewer.showGrid = !viewer.showGrid }
        IconButton(
            icon = Assets.Hollowengine.Textures.Gui.Icons.LAYERS_ID,
            tooltip = Lang.Hollowengine.Gui.ModelEditor.TOGGLE_WIREFRAME.lang,
            iconSize = 12f,
            active = viewer.showWireframe,
        ) { viewer.showWireframe = !viewer.showWireframe }
        IconButton(
            icon = Assets.Hollowengine.Textures.Gui.Icons.BOX_ID,
            tooltip = Lang.Hollowengine.Gui.ModelEditor.TOGGLE_BOUNDS.lang,
            iconSize = 12f,
            active = viewer.showBoundingBox,
        ) { viewer.showBoundingBox = !viewer.showBoundingBox }
        IconButton(
            icon = Assets.Hollowengine.Textures.Gui.Icons.Rig.SKELETON_ID,
            tooltip = Lang.Hollowengine.Gui.RigEditor.TOGGLE_SKELETON.lang,
            iconSize = 12f,
            active = state.showSkeleton,
        ) { state.showSkeleton = !state.showSkeleton }
        IconButton(
            icon = Assets.Hollowengine.Textures.Gui.Icons.Rig.COLLIDERS_ID,
            tooltip = Lang.Hollowengine.Gui.RigEditor.TOGGLE_COLLIDERS.lang,
            iconSize = 12f,
            active = state.showColliders,
        ) { state.showColliders = !state.showColliders }
        IconButton(
            icon = Assets.Hollowengine.Textures.Gui.Icons.RELOAD_ID,
            tooltip = Lang.Hollowengine.Gui.ModelEditor.TOGGLE_AUTO_ROTATE.lang,
            iconSize = 12f,
            active = viewer.autoRotate,
        ) { viewer.autoRotate = !viewer.autoRotate }
        IconButton(
            icon = Assets.Hollowengine.Textures.Gui.Icons.Timeline.FRAME_ID,
            tooltip = Lang.Hollowengine.Gui.ModelEditor.RESET_CAMERA.lang,
            iconSize = 12f,
        ) { viewer.frame() }
        IconButton(
            icon = PartIcons.ADD,
            tooltip = Lang.Hollowengine.Gui.Ide.Objects.NEW_PREFAB.lang,
            iconSize = 12f,
        ) {
            val basePath = if (path.endsWith(".geo.json", ignoreCase = true)) {
                path.dropLast(".geo.json".length)
            } else {
                path.substringBeforeLast('.')
            }
            HollowIdeOverlay.openOrCreate("$basePath${ScenePrefab.EXTENSION}") {
                ScenePrefab.of(base = state.modelId).bytes()
            }
        }
    }
}

@Composable
private fun ModelAnimationDropdown(state: ModelEditorState, info: ModelViewerInfo) {
    var menuOpen by remember { mutableStateOf(false) }
    val animations = info.animations
    val active = state.activeClipName
    val items = buildList {
        add(
            UiDropdownItem(
                label = Lang.Hollowengine.Gui.ModelEditor.NONE.lang,
                mark = UiMenuParts.radio(active == null),
            ) { state.selectAnimation(null, info.model) },
        )
        for (clip in animations) {
            add(
                UiDropdownItem(
                    label = clip.name,
                    mark = UiMenuParts.radio(active == clip.name),
            ) { state.selectAnimation(clip, info.model) },
            )
        }
    }
    UiDropdown(
        id = "model-anim-selector",
        label = active ?: if (animations.isEmpty()) Lang.Hollowengine.Gui.ModelEditor.NO_ANIMATIONS.lang else Lang.Hollowengine.Gui.ModelEditor.NONE.lang,
        expanded = menuOpen,
        onExpandedChange = { menuOpen = it },
        items = items,
        icon = Assets.Hollowengine.Textures.Gui.Icons.Timeline.FILM_ID,
        tags = listOf("timeline-dropdown"),
    )
}

@Composable
private fun ModelNoAnimationTimelineBody() {
    Box(
        id = "model-timeline-empty",
        modifier = Modifier.size(100.percent, 0.px).grow(1f).background(TimelineColors.Background),
    ) {
        Text(
            Lang.Hollowengine.Gui.ModelEditor.NO_ANIMATION_TIMELINE_HINT.lang,
            modifier = Modifier.align(horizontal = UiAlign.CENTER, vertical = UiAlign.CENTER).fontSize(11f)
                .foreground(TimelineColors.Muted),
        )
    }
}

private fun modelSceneTarget(state: ModelEditorState, path: String): SceneTarget {
    val viewer = state.viewer
    val nodeById = HashMap<String, SceneObject>()

    fun MutableList<UiTreeItem<Any?>>.appendNodes(nodes: List<SceneObject>, depth: Int, forceExpand: Boolean = false) {
        for (node in nodes) {
            val id = modelTreeNodeId(node)
            nodeById[id] = node
            val children = node.poseChildren
            val hasChildren = children.isNotEmpty()
            val open = forceExpand || id in state.expanded
            add(
                UiTreeItem(
                    id = id,
                    label = node.poseName,
                    depth = depth,
                    payload = node,
                    icon = WorldObjectParts.nodeIcon(node),
                    hasChildren = hasChildren,
                    expanded = open,
                    selected = state.selectedNode === node,
                    tags = if (node.localVisible) emptyList() else listOf("scene-node-hidden"),
                ),
            )
            if (hasChildren && open) appendNodes(children, depth + 1, forceExpand)
        }
    }

    val items = buildList<UiTreeItem<Any?>> {
        val roots = viewer.nodes
        add(
            UiTreeItem(
                id = ModelRootId,
                label = state.title,
                depth = 0,
                payload = null,
                icon = PartIcons.MODEL,
                hasChildren = roots.isNotEmpty(),
                expanded = state.rootExpanded,
                selected = state.selectedNode == null,
            ),
        )
        if (state.rootExpanded) appendNodes(roots, depth = 1)
    }

    fun filterNodes(nodes: List<SceneObject>, query: String, out: MutableList<UiTreeItem<Any?>>, depth: Int = 1) {
        for (node in nodes) {
            val matches = node.poseName.contains(query, ignoreCase = true)
            val matchedDescendants = ArrayList<UiTreeItem<Any?>>()
            filterNodes(node.poseChildren, query, matchedDescendants, depth + 1)
            if (matches || matchedDescendants.isNotEmpty()) {
                val id = modelTreeNodeId(node)
                nodeById[id] = node
                out += UiTreeItem(
                    id = id,
                    label = node.poseName,
                    depth = depth,
                    payload = node,
                    icon = WorldObjectParts.nodeIcon(node),
                    hasChildren = matchedDescendants.isNotEmpty(),
                    expanded = matchedDescendants.isNotEmpty(),
                    selected = state.selectedNode === node,
                    tags = if (node.localVisible) emptyList() else listOf("scene-node-hidden"),
                )
                out += matchedDescendants
            }
        }
    }

    return SceneTarget(
        id = "model-scene-$path",
        readOnly = true,
        items = items,
        onSelect = { id ->
            state.selectNode(if (id == ModelRootId) null else nodeById[id])
        },
        onToggle = { id ->
            when {
                id == ModelRootId -> state.rootExpanded = !state.rootExpanded
                id in nodeById -> if (!state.expanded.add(id)) state.expanded.remove(id)
            }
        },
        search = { query ->
            buildList {
                add(
                    UiTreeItem(
                        id = ModelRootId,
                        label = state.title,
                        depth = 0,
                        payload = null,
                        icon = PartIcons.MODEL,
                        hasChildren = viewer.nodes.isNotEmpty(),
                        expanded = true,
                        selected = state.selectedNode == null,
                    ),
                )
                filterNodes(viewer.nodes, query, this)
            }
        },
        rowTail = { item ->
            val node = nodeById[item.id]?.takeUnless { it.isRemoved } ?: return@SceneTarget
            SceneNodeEyeButton("model-eye-${item.id}", node.localVisible) {
                if (!node.isRemoved) viewer.toggleNodeVisibility(node)
            }
        },
    )
}

private fun modelInspectorTarget(state: ModelEditorState, path: String, info: State<ModelViewerInfo>): InspectorTarget {
    val viewer = state.viewer
    val selected = state.selectedNode
    val selectedName = selected?.let { it.modelSource?.let { selected.poseName } ?: selected.name }
    val selectedId = selected?.let { it.modelSource?.index?.toString() ?: it.address.toString() }
    return InspectorTarget(
        id = "model-inspector-$path:${selectedId ?: ModelRootId}",
        title = selectedName ?: state.title,
        icon = if (selected != null) WorldObjectParts.nodeIcon(selected) else PartIcons.MODEL,
    ) {
        val current = info.value
        var infoExpanded by remember(path) { mutableStateOf(true) }
        var metaExpanded by remember(path) { mutableStateOf(false) }

        if (selected != null && selectedName != null && selectedId != null) {
            var nodeExpanded by remember(selected) { mutableStateOf(true) }
            CollapsibleSection(
                title = selectedName,
                expanded = nodeExpanded,
                id = "model-section-node-$selectedId",
                icon = WorldObjectParts.nodeIcon(selected),
                onToggle = { nodeExpanded = !nodeExpanded },
            ) {
                Readonly(Lang.Hollowengine.Gui.RigEditor.NAME.lang, selectedName)
                val visible = remember(selected, viewer.nodeVisibilityRevision) { selected.localVisible }
                ToggleRow(Lang.Hollowengine.Gui.RigEditor.VISIBLE.lang, visible) {
                    viewer.toggleNodeVisibility(selected)
                }
            }
            Box(tags = listOf("insp-divider"))
        }

        CollapsibleSection(
            title = Lang.Hollowengine.Gui.ModelEditor.INFO.lang,
            expanded = infoExpanded,
            id = "model-section-info",
            icon = VfxIcons.STATS,
            onToggle = { infoExpanded = !infoExpanded },
        ) {
            Readonly(Lang.Hollowengine.Gui.ModelEditor.POLYGONS.lang, current.triangles.toString())
            Readonly(Lang.Hollowengine.Gui.ModelEditor.NODES.lang, current.nodeCount.toString())
            Readonly(Lang.Hollowengine.Gui.ModelEditor.SHAPE_KEYS.lang, current.shapekeys.toString())
            Readonly(Lang.Hollowengine.Gui.ModelEditor.ANIMATIONS.lang, current.animations.size.toString())
        }

        Box(tags = listOf("insp-divider"))
        ModelMetadataSection(
            modelPath = path,
            viewer = viewer,
            loaded = current.model,
            expanded = metaExpanded,
            onToggle = { metaExpanded = !metaExpanded },
        )
    }
}

private fun modelText(name: String): String = "hollowengine.gui.model_editor.$name".lang
