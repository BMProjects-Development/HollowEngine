package ru.hollowhorizon.hollowengine.client.ui.ide.panels

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.models.internal.v2.isNodeVisible
import ru.hollowhorizon.hollowengine.client.models.internal.v2.poseChildren
import ru.hollowhorizon.hollowengine.common.models.poseIndex
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOverlay
import ru.hollowhorizon.hollowengine.client.ui.ide.files.bytes
import ru.hollowhorizon.hollowengine.client.ui.inspector.CollapsibleSection
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorStylesheet
import ru.hollowhorizon.hollowengine.client.ui.inspector.Readonly
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab

private const val GridIcon = "hollowengine:textures/gui/icons/graph.svg"
private const val WireframeIcon = "hollowengine:textures/gui/icons/layers.svg"
private const val BoundingBoxIcon = "hollowengine:textures/gui/icons/box.svg"
private const val AutoRotateIcon = "hollowengine:textures/gui/icons/reload.svg"
private const val PlayIcon = "hollowengine:textures/gui/icons/play.svg"
private const val PauseIcon = "hollowengine:textures/gui/icons/pause.svg"
private const val VisibleIcon = "hollowengine:textures/gui/icons/visible.svg"
private const val InvisibleIcon = "hollowengine:textures/gui/icons/invisible.svg"
private const val RigIcon = "hollowengine:textures/gui/icons/graph.svg"

private fun String.toModelId(): String = substringAfter("assets/").replaceFirst("/", ":")

/**
 * IDE dock panel for model files, the engine-UI successor of the Kool `ModelEditorFile`. Renders a
 * [Model] preview (raw-GL `drawGl`) with orbit controls, an animation control bar and a collapsible
 * inspection sidebar (info, animations, node tree). Styling lives in `ui/styles/model-editor.hss`.
 */
@Composable
internal fun ModelEditorPanel(path: String) {
    val viewer = remember(path) { ModelViewerState(path.toModelId()) }
    val frameTick = remember { mutableStateOf(0L) }
    LaunchedEffect(viewer) {
        while (true) {
            withFrameNanos { }
            if (viewer.isAnimating()) frameTick.value++
        }
    }

    var sidebarWidth by remember { mutableStateOf(260f) }

    val loaded by viewer.modelFlow.collectAsState()
    var framed by remember(path) { mutableStateOf(false) }
    LaunchedEffect(loaded, path) {
        if (!framed) framed = viewer.frame()
    }

    Row(
        tags = listOf("model-editor-root"),
        modifier = Modifier.style("hollowengine:ui/styles/model-editor.hss").size(100.percent, 100.percent),
    ) {
        Box(tags = listOf("model-viewer-pane")) {
            Model(viewer, modifier = Modifier.size(100.percent, 100.percent))
            Text(viewer.model, tags = listOf("model-title"))
            ModelToolbar(viewer, path)
            ModelAnimationBar(viewer, frameTick)
        }
        SidebarSplitter(sidebarWidth) { sidebarWidth = it }
        ModelSidebar(viewer, sidebarWidth, loaded)
    }
}

private const val SidebarMinWidth = 190f
private const val SidebarMaxWidth = 460f

@Composable
private fun SidebarSplitter(width: Float, onWidthChange: (Float) -> Unit) {
    val dragStart = remember { floatArrayOf(width) }
    Box(
        tags = listOf("model-splitter"),
        modifier = Modifier.size(5.px, 100.percent)
            .input(hoverable = true, draggable = true)
            .cursor(UiCursorShape.RESIZE_HORIZONTAL)
            .onPress { dragStart[0] = width }
            .onDrag { event ->
                onWidthChange((dragStart[0] - event.dragTotalX).coerceIn(SidebarMinWidth, SidebarMaxWidth))
                event.consume()
            },
    )
}

@Composable
private fun ModelToolbar(viewer: ModelViewerState, path: String) {
    Column(tags = listOf("model-toolbar")) {
        ToggleChip(GridIcon, viewer.showGrid) { viewer.showGrid = !viewer.showGrid }
        ToggleChip(WireframeIcon, viewer.showWireframe) { viewer.showWireframe = !viewer.showWireframe }
        ToggleChip(BoundingBoxIcon, viewer.showBoundingBox) { viewer.showBoundingBox = !viewer.showBoundingBox }
        ToggleChip(AutoRotateIcon, viewer.autoRotate) { viewer.autoRotate = !viewer.autoRotate }
        ToggleChip(RigIcon, false) {
            val basePath = if (path.endsWith(".geo.json", ignoreCase = true)) {
                path.dropLast(".geo.json".length)
            } else {
                path.substringBeforeLast('.')
            }
            HollowIdeOverlay.openOrCreate("$basePath${ScenePrefab.EXTENSION}") {
                ScenePrefab.of(base = path.toModelId()).bytes()
            }
        }
    }
}

@Composable
private fun ToggleChip(icon: String, active: Boolean, onToggle: () -> Unit) {
    Box(
        tags = if (active) listOf("model-chip", "selected") else listOf("model-chip"),
        modifier = Modifier.cursor(UiCursorShape.HAND).onClick { onToggle() },
    ) {
        Image(icon, tags = if (active) listOf("model-chip-icon", "selected") else listOf("model-chip-icon"))
    }
}

@Composable
private fun ModelAnimationBar(viewer: ModelViewerState, frameTick: State<Long>) {
    viewer.modelFlow.collectAsState().value
    var dropdownOpen by remember { mutableStateOf(false) }
    val animations = viewer.animations
    val current = viewer.currentAnimation

    Column(tags = listOf("model-anim-bar")) {
        Text(modelText("animation"), tags = listOf("model-anim-title"))

        Row(tags = listOf("model-anim-controls")) {
            UiDropdown(
                id = "model-anim-dropdown",
                label = current?.name ?: if (animations.isEmpty()) modelText("no_animations") else modelText("none"),
                expanded = dropdownOpen,
                onExpandedChange = { dropdownOpen = it },
                items = animations.mapIndexed { index, animation ->
                    UiDropdownItem(
                        label = animation.name,
                        onClick = { viewer.selectAnimation(index) },
                    )
                },
                tags = listOf("model-anim-dropdown"),
            )

            val playing = viewer.isPlaying(viewer.selectedAnimation)
            IconButton(if (playing) PauseIcon else PlayIcon, tooltip = null, active = playing, tags = listOf("model-play")) {
                viewer.togglePlayback()
            }
        }

        frameTick.value
        if (viewer.isPlaying(viewer.selectedAnimation) && current != null && current.duration > 0f) {
            val progress = viewer.currentAnimationProgress
            Box(tags = listOf("model-progress-track")) {
                Box(
                    tags = listOf("model-progress-fill"),
                    modifier = Modifier.size((progress * 100f).percent, 100.percent),
                )
            }
        }
    }
}

@Composable
private fun ModelSidebar(viewer: ModelViewerState, width: Float, loaded: Any?) {
    val expanded = remember { mutableStateMapOf("info" to true, "animations" to true, "nodes" to true) }

    Column(
        tags = listOf("model-sidebar"),
        modifier = Modifier.style(InspectorStylesheet).size(width.px, 100.percent).scrollable(horizontal = false),
    ) {
        CollapsibleSection(modelText("info"), expanded["info"] == true, onToggle = { expanded["info"] = expanded["info"] != true }) {
            Readonly(modelText("polygons"), viewer.triangles.toString())
            Readonly(modelText("animations"), viewer.animations.size.toString())
            Readonly(modelText("shape_keys"), viewer.shapekeys.toString())
        }

        CollapsibleSection(
            modelText("animations"),
            expanded["animations"] == true,
            onToggle = { expanded["animations"] = expanded["animations"] != true },
        ) {
            val animations = viewer.animations
            if (animations.isEmpty()) {
                Text(modelText("no_animations"), tags = listOf("model-empty"))
            }
            animations.forEachIndexed { index, animation ->
                key(animation.name) {
                    val selected = index == viewer.selectedAnimation
                    Row(
                        id = "model-anim-item-${animation.name}",
                        tags = if (selected) listOf("model-anim-item", "selected") else listOf("model-anim-item"),
                        modifier = Modifier.cursor(UiCursorShape.HAND).onClick { viewer.selectAnimation(index) },
                    ) {
                        Text(animation.name)
                    }
                }
            }
        }

        CollapsibleSection(modelText("nodes"), expanded["nodes"] == true, onToggle = { expanded["nodes"] = expanded["nodes"] != true }) {
            ModelNodeTree(viewer, loaded)
        }
    }
}

@Composable
private fun ModelNodeTree(viewer: ModelViewerState, loaded: Any?) {
    val expandedIds = remember(viewer) { mutableStateListOf<String>() }
    val items = remember(loaded, expandedIds.toList(), viewer.nodeVisibilityRevision) {
        buildList<UiTreeItem<SceneObject>> { appendNodeItems(viewer.nodes, expandedIds) }
    }

    if (items.isEmpty()) {
        Text(modelText("no_nodes"), tags = listOf("model-empty"))
        return
    }

    fun toggleExpand(item: UiTreeItem<SceneObject>) {
        if (item.id in expandedIds) expandedIds.remove(item.id) else expandedIds.add(item.id)
    }

    UiTreeView(
        items = items,
        onToggle = { toggleExpand(it) },
        onSelect = { item, _ -> if (item.hasChildren) toggleExpand(item) },
        onIconClick = { viewer.toggleNodeVisibility(it.payload) },
        fillRowWidth = false,
        modifier = Modifier.size(100.percent, 220.px),
        tags = listOf("model-node-tree"),
    )
}

private fun MutableList<UiTreeItem<SceneObject>>.appendNodeItems(
    nodes: List<SceneObject>,
    expandedIds: List<String>,
    depth: Int = 0,
) {
    nodes.forEach { node ->
        val id = node.poseIndex.toString()
        val children = node.poseChildren
        val hasChildren = children.isNotEmpty()
        val isExpanded = id in expandedIds
        add(
            UiTreeItem(
                id = id,
                label = node.poseName,
                depth = depth,
                payload = node,
                icon = if (node.isNodeVisible) VisibleIcon else InvisibleIcon,
                hasChildren = hasChildren,
                expanded = isExpanded,
                selected = false,
            )
        )
        if (hasChildren && isExpanded) appendNodeItems(children, expandedIds, depth + 1)
    }
}


private fun modelText(name: String): String = "hollowengine.gui.model_editor.$name".lang
