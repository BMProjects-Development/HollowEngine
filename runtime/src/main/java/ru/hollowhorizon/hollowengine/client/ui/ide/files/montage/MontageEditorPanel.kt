package ru.hollowhorizon.hollowengine.client.ui.ide.files.montage

import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.models.internal.animator.*
import ru.hollowhorizon.hollowengine.client.models.internal.v2.walkPoseNodes
import ru.hollowhorizon.hollowengine.client.render.DebugSkeletonRenderer
import ru.hollowhorizon.hollowengine.client.render.SceneDebugOverlays
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeMontageDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animator.AnimatorColors
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animator.AnimatorStylesheet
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
import ru.hollowhorizon.hollowengine.common.colliders.placeSceneColliders
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.LayerBlendMode
import ru.hollowhorizon.hollowengine.common.models.MontageAssets
import ru.hollowhorizon.hollowengine.common.models.MontageLayerSpec
import ru.hollowhorizon.hollowengine.common.models.MontageMoment
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.vfx.VfxComponent
import kotlin.time.Duration.Companion.milliseconds

private const val AutoSaveDelayMillis = 900L

private const val PlayIcon = "hollowengine:textures/gui/icons/timeline/play.svg"
private const val PauseIcon = "hollowengine:textures/gui/icons/timeline/pause.svg"
private const val SkeletonIcon = "hollowengine:textures/gui/icons/rig/skeleton.svg"
private const val ColliderIcon = "hollowengine:textures/gui/icons/rig/colliders.svg"
private const val KeyIcon = "hollowengine:textures/gui/icons/timeline/key_add.svg"

/**
 * The editor for a `.montage` file.
 */
@Composable
internal fun MontageEditorPanel(file: HollowIdeOpenFile) {
    val document = file.document as HollowIdeMontageDocument
    val state = remember(document) { document.editorState { MontageEditorState(document, file.path) } }
    val session = state.session
    val viewer = state.viewer
    val model by viewer.modelFlow.collectAsState()

    LaunchedEffect(document.revision, model) {
        file.updateDirty(document.isModified)
        state.syncModel()
        session.sync(model)
        if (!document.isModified) return@LaunchedEffect
        delay(AutoSaveDelayMillis.milliseconds)
        if (document.isModified && file.save() && !file.isRemote) state.publish()
    }

    LaunchedEffect(document) {
        var last = 0L
        while (isActive) {
            withFrameNanos { now ->
                val delta = if (last == 0L) 0f else ((now - last) / 1e9f).coerceIn(0f, 0.1f)
                last = now
                if (session.timeline.isPlaying) session.timeline.onUpdate(delta)
                state.frame++
            }
        }
    }

    val selectedEntry = state.selectedComponent?.let { session.componentEntry(it) }
    val selectedNode = state.nodeAt(state.selectedPath)
    viewer.debugBackdrop = { lines -> SceneDebugOverlays.floor(lines) }
    viewer.debugFill = { shapes ->
        if (state.showSkeleton) {
            val colors = SceneDebugOverlays.boneColors(viewer.mount.sceneRoot)
            DebugSkeletonRenderer.fill(viewer.mount.sceneRoot, shapes, state.selectedBoneName, colors::get)
        }
    }
    viewer.decalOverlay = { key ->
        val decal = selectedEntry?.spec as? Decal
        val expectedBone = selectedEntry?.key?.boneName().orEmpty()
        decal != null && key == "$expectedBone/${decal.id}"
    }
    viewer.debugDraw = { lines ->
        val root = viewer.mount.sceneRoot
        val selectedId = (selectedEntry?.spec as? Sound)?.id ?: (selectedEntry?.spec as? Decal)?.id
        if (state.showSkeleton) SceneDebugOverlays.ikOverlay(lines, root, selectedNode)
        if (state.showColliders) {
            SceneDebugOverlays.colliders(lines, root.placeSceneColliders(Mat4f.IDENTITY, Vec3.ZERO))
            SceneDebugOverlays.soundAreas(lines, root, selectedId)
            SceneDebugOverlays.decalShapes(lines, root, selectedId)
        }
    }

    LaunchedEffect(state.selectedPath, state.selectedComponent, document.revision) {
        if (state.pick is MontagePick.Clip || state.pick is MontagePick.Playback) {
            session.timeline.selectSegment(null, null)
        }
        if (state.selectedPath.isEmpty() && state.selectedComponent == null && state.sceneLane != null) return@LaunchedEffect
        state.sceneLane = null
        val path = state.selectedPath
        val components = session.componentEntries().filter { it.key.path == path }.map { it.key }
        val activeComponent = state.selectedComponent?.takeIf { key -> components.any { it == key } }
        session.select(path, components, selectedComponent = activeComponent)
    }

    val bones = remember(model) { viewer.nodes.flatMap { node -> node.walkPoseNodes().map(SceneObject::poseName) } }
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

    PublishTimeline(source = "montage-${file.path}", key = file.path) {
        TimelineTarget(
            id = "montage-${file.path}",
            controller = session.timeline,
            refresh = session::commit,
            recordable = true,
        )
    }

    Column(
        tags = listOf("ide-file-panel"),
        modifier = Modifier.style(AnimatorStylesheet).background(AnimatorColors.Canvas).focusScope()
            .onKeyInput { input ->
                val keying = !input.repeat && HollowKeys.INSERT_KEY.matches(input)
                if (keying) {
                    state.keyMenu = state.pointerMenuRect()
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
            mode = UiBoxMode.STACK,
            modifier = Modifier.size(100.percent, 0.px).grow(1f).onPlaced { state.viewportRect = it }.onHover { event ->
                    state.pointerX = event.x
                    state.pointerY = event.y
                },
        ) {
            key(viewer) {
                Model(
                    state = viewer,
                    id = "montage-viewport-${file.path}",
                    modifier = Modifier.size(100.percent, 100.percent).input(hoverable = true, clickable = true)
                        .onClick { event ->
                            if (event.button != 0) return@onClick
                            val hit = viewer.bonesAt(event.localX, event.localY).firstOrNull()
                            val path = hit?.let { PrefabOpEditor.relativePath(viewer.mount.sceneRoot, it) }.orEmpty()
                            state.select(path, null)
                        },
                )
            }
            val cameraTurn = remember(viewer) { OrbitCameraTurn(viewer) }
            ViewAxes(cameraTurn, Modifier.align(UiAlign.END, UiAlign.START).margin(8.px).focusScope())
            Toolbar(state)
            KeyInsertMenu(
                state.keyMenu,
                onPick = { parts -> session.keyPicked(state.selectedPath, state.selectedComponent, parts) }) {
                state.keyMenu = null
            }
            if (document.montage.previewModel.isBlank()) Text(
                montageText("no_preview_model"),
                modifier = Modifier.position(8.px, 32.px).fontSize(10f).foreground(AnimatorColors.Muted)
                    .inputTransparent(),
            )
        }
    }
}

@Composable
private fun Toolbar(state: MontageEditorState) {
    val timeline = state.session.timeline
    Row(tags = listOf("viewport-toolbar"), modifier = Modifier.position(8.px, 8.px)) {
        IconButton(
            icon = if (timeline.isPlaying) PauseIcon else PlayIcon,
            tooltip = HollowKeys.PLAY.hint(montageText(if (timeline.isPlaying) "pause" else "play")),
            iconSize = 12f,
            active = timeline.isPlaying,
        ) { timeline.isPlaying = !timeline.isPlaying }
        IconButton(PREVIEW_RESET_ICON, playbackText("preview_reset"), iconSize = 12f) { state.preview.reset() }
        IconButton(KeyIcon, HollowKeys.INSERT_KEY.hint(montageText("key_picked")), iconSize = 12f) {
            state.session.keyPicked(state.selectedPath, state.selectedComponent)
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
    }
}

/**
 * What the montage editor is looking at: the preview model viewer, scene selection, timeline, and picked segment.
 */
internal class MontageEditorState(val document: HollowIdeMontageDocument, private val path: String) {
    val title: String = path.substringAfterLast('/').substringBeforeLast('.')

    /** The clips, the events or the sections, when the scene picked them in place of a node; null otherwise. */
    var sceneLane by mutableStateOf<String?>(null)

    /** Where the insert-key menu is open, at the pointer over the preview; null while it is closed. */
    var keyMenu by mutableStateOf<UiRect?>(null)

    var viewportRect: UiRect = UiRect.Zero
    var pointerX: Float = Float.NaN
    var pointerY: Float = Float.NaN

    var selectedPath by mutableStateOf<List<ScenePathSegment>>(emptyList())
        private set

    var selectedComponent by mutableStateOf<MontageComponentKey?>(null)
        private set

    val expanded = mutableStateSetOf<String>()
    var rootExpanded by mutableStateOf(true)
    var showSkeleton by mutableStateOf(true)
    var showColliders by mutableStateOf(true)

    val selectedBoneName: String? get() = selectedPath.lastOrNull()?.name

    val session = MontageTimelineSession(document) { viewer.mount.sceneRoot }.also { session ->
        session.clips = { viewer.animations.associate { it.name to it.duration } }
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
        preview.onReset = { session.timeline.applyCurrentTime(0f) }
    }

    /** The block or marker picked on the timeline, which the inspector shows instead of the scene's pick. */
    var pick by mutableStateOf<MontagePick?>(null)

    private var previewModel: String = document.montage.previewModel

    var viewer by mutableStateOf(viewerFor(previewModel))
        private set

    /** Ticks every frame, so what is drawn over the preview follows the playhead. */
    var frame by mutableStateOf(0L)

    fun select(path: List<ScenePathSegment>, component: MontageComponentKey? = null) {
        selectedPath = path
        selectedComponent = component
        sceneLane = null
    }

    fun nodeAt(path: List<ScenePathSegment>): SceneObject? {
        val root = viewer.mount.sceneRoot
        if (root.isRemoved) return null
        return if (path.isEmpty()) root else root.resolveRelative(path)?.takeUnless { it.isRemoved }
    }

    fun componentLabelFor(key: MontageComponentKey): String =
        session.componentEntry(key)?.let { componentLabel(it.spec) } ?: key.id.toString()

    fun pointerMenuRect(): UiRect {
        val x = if (pointerX.isFinite()) pointerX else viewportRect.x + viewportRect.width * 0.5f
        val y = if (pointerY.isFinite()) pointerY else viewportRect.y + viewportRect.height * 0.5f
        return UiRect(x, y, 0f, 0f)
    }

    /** Builds the preview again when the montage names another model to show it on. */
    fun syncModel() {
        val wanted = document.montage.previewModel
        if (wanted == previewModel) return
        previewModel = wanted
        viewer = viewerFor(wanted)
    }

    /** Hands the saved montage to both sides, so what plays it in the world plays it as it is now. */
    fun publish() {
        MontageAssets.put(montageId(path), document.montage)
    }

    private fun viewerFor(model: String): ModelViewerState = ModelViewerState(model).also { viewer ->
        viewer.animator.add(PreviewLayer())
        viewer.effectClock = { session.timeline.currentTime }
        viewer.playsSounds = true
        viewer.effectEmitting = { bone, id, seconds ->
            val sceneOp = document.montage.sceneOps.firstOrNull { entry ->
                val op = entry.op as? PrefabOp.SetComponent ?: return@firstOrNull false
                val opBone = op.path.lastOrNull()?.name
                if (opBone != bone) return@firstOrNull false
                val spec = runCatching { SceneComponentData.readPrefab(op.component).data }.getOrNull()
                (spec as? VfxComponent)?.id == id
            }
            sceneOp?.isActive(seconds) ?: true
        }
    }

    /** Plays the montage where the playhead is, and lays what it holds over the scene. */
    private inner class PreviewLayer : AnimationLayer {
        override val id: String = "montage-preview"
        override val priority: Int = MontageLayerSpec.PRIORITY
        override val blendMode: LayerBlendMode = LayerBlendMode.Override

        override fun sample(target: PoseTarget, context: AnimatorEvaluationContext): LayerPose {
            val montage = session.withHeldMontage(document.montage)
            val time = session.timeline.currentTime.coerceIn(0f, montage.duration)
            context.montages += MontageMoment(montage, time, 1f)
            return LayerPose(MontageSampler.sample(montage, time, target, target.poseNodesByIndex.keys))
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
        id = id,
        label = label,
        depth = 0,
        payload = null,
        icon = icon,
        hasChildren = false,
        expanded = false,
        selected = state.sceneLane == id,
    )

    items += laneItem(ClipsItem, "${montageText("group_clips")}  ●${state.document.montage.clips.size}", ClipsIcon)
    items += laneItem(EventsItem, "${montageText("group_events")}  ●${state.document.montage.events.size}", EventsIcon)
    items += laneItem(
        SectionsItem,
        "${playbackText("sections")}  ●${state.document.montage.sections.size}",
        SectionsIcon
    )

    fun appendNode(node: SceneObject, path: List<ScenePathSegment>, label: String, depth: Int) {
        if (node.isRemoved) return
        val id =
            if (path.isEmpty()) "${NodePrefix}root" else "$NodePrefix${path.joinToString("/") { "${it.name}#${it.occurrence}" }}"
        nodeById[id] = node to path
        val children = node.physicalChildren.filter { !it.isRemoved && !it.isSynthetic && it.isPersistent }
        val components = entriesByPath[path].orEmpty()
        val hasChildren = children.isNotEmpty() || components.isNotEmpty()
        val open = if (path.isEmpty()) state.rootExpanded else id in state.expanded
        val isSelected = state.sceneLane == null && state.selectedComponent == null && state.selectedPath == path
        items += UiTreeItem<Any?>(
            id = id,
            label = label,
            depth = depth,
            payload = node,
            icon = PartIcons.BONE,
            hasChildren = hasChildren,
            expanded = open,
            selected = isSelected,
        )
        if (!open) return
        components.forEach { entry ->
            val compId = "$CompPrefix${entry.key.storageKey()}"
            compById[compId] = entry
            items += UiTreeItem<Any?>(
                id = compId,
                label = componentLabel(entry.spec),
                depth = depth + 1,
                payload = entry,
                icon = componentIcon(entry.spec),
                hasChildren = false,
                expanded = false,
                selected = state.sceneLane == null && state.selectedComponent == entry.key,
            )
        }
        children.forEach { child ->
            val childPath = path + ScenePathSegment(child.name, child.importedOccurrence ?: 1)
            appendNode(child, childPath, child.name, depth + 1)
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
            when {
                id == "${NodePrefix}root" -> state.rootExpanded = !state.rootExpanded
                id in nodeById -> if (!state.expanded.add(id)) state.expanded.remove(id)
            }
        },
        menu = { id ->
            when (id) {
                ClipsItem -> session.clips().keys.sorted().map { name ->
                    UiDropdownItem(name) {
                        session.addClip(name, session.timeline.currentTime, session.clips().getValue(name))
                    }
                }.let { listOf(UiDropdownItem(montageText("add_clip"), children = it)) }

                EventsItem -> listOf(UiDropdownItem(playbackText("add_event")) { session.playback.addEvent(session.timeline.currentTime) })
                SectionsItem -> listOf(UiDropdownItem(playbackText("add_section")) { session.playback.addSection(session.timeline.currentTime) })
                else -> buildList {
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
            }
        },
        onIconClick = { id ->
            if (id !in VirtualItems) {
                nodeById[id]?.first?.let(state.viewer::toggleNodeVisibility)
            }
        },
        history = state.document.history,
    )
}

/** The id a montage file goes by in scripts and animators: `<namespace>:montages/<name>`. */
internal fun montageId(path: String): String =
    path.substringAfter("assets/").replaceFirst("/", ":").removeSuffix(".montage")

internal fun montageKey(name: String): String = "hollowengine.gui.montage_editor.$name"

internal fun montageText(name: String): String = montageKey(name).lang
