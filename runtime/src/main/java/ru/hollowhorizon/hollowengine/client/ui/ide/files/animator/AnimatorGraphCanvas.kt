package ru.hollowhorizon.hollowengine.client.ui.ide.files.animator

import androidx.compose.runtime.*
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.graph.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimatorDocument
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.widgets.ContextMenu
import ru.hollowhorizon.hollowengine.client.ui.widgets.IconButton
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

internal const val AnimatorCanvasId = "animator-canvas"
private const val NodeHeight = 46f
private const val NodeMinWidth = 96f
private const val NodeMaxWidth = 260f
private const val ParallelOffset = 14f
private const val PlayIcon = Assets.Hollowengine.Textures.Gui.Icons.PLAY_ID
private const val StateIcon = Assets.Hollowengine.Textures.Gui.Icons.STATE_ID
private const val AnyStateIcon = Assets.Hollowengine.Textures.Gui.Icons.ANY_STATE_ID
private const val ResetIcon = Assets.Hollowengine.Textures.Gui.Icons.RELOAD_ID

/** Where a right click landed: on a state, on a transition, or on the empty canvas. */
private sealed interface CanvasMenuTarget {
    data class State(val stateId: String) : CanvasMenuTarget
    data class Transition(val link: AnimatorSelection.Transition) : CanvasMenuTarget
    data object Empty : CanvasMenuTarget
}

private data class CanvasMenu(val target: CanvasMenuTarget, val screenX: Float, val screenY: Float, val at: GraphPoint)

/** A link being drawn out of a state with Ctrl held, toward the pointer. */
private data class PendingLink(val from: String, val canvasX: Float, val canvasY: Float)

/**
 * The state machine of a controller layer, as a graph: states are nodes, transitions are arrows, and a
 * Ctrl-drag from one state to another adds a transition.
 */
@Composable
internal fun AnimatorGraphCanvas(
    document: HollowIdeAnimatorDocument,
    layerId: String,
    controller: AnimationControllerLayerSpec,
    selection: AnimatorSelection,
    view: GraphViewState,
    onSelect: (AnimatorSelection) -> Unit,
    modifier: Modifier,
) {
    val animator = document.animator
    var canvas by remember { mutableStateOf(UiRect.Zero) }
    var menu by remember(layerId) { mutableStateOf<CanvasMenu?>(null) }
    var link by remember(layerId) { mutableStateOf<PendingLink?>(null) }
    val dragOrigin = remember(layerId) { floatArrayOf(0f, 0f) }

    val positions = animator.nodeLayout(layerId) + anyStatePosition(animator, layerId, controller)
    val boxes = positions.mapValues { (stateId, point) ->
        GraphRect(point.x, point.y, nodeWidth(stateId, controller.state(stateId).subtitle()), NodeHeight)
    }
    val onCanvas = boxes.mapValues { (_, box) -> box.toCanvas(view) }
    val transitionCurves = controller.transitionCurves(onCanvas, view.zoom)

    fun keyOf(transition: AnimationControllerTransitionSpec) =
        AnimatorSelection.Transition(layerId, transition.from, transition.to)

    /** Ends a link being drawn: a transition to the state it was dropped on, or nothing. */
    fun finishLink() {
        val drawn = link ?: return
        link = null
        val target = onCanvas.entries.firstOrNull { it.value.contains(drawn.canvasX, drawn.canvasY) }?.key
        if (target != null && target != drawn.from && target != ANY_STATE) {
            document.edit { it.withTransition(layerId, AnimationControllerTransitionSpec(from = drawn.from, to = target)) }
        }
    }

    val pending = link
    GraphCanvas(
        id = AnimatorCanvasId,
        view = view,
        modifier = modifier,
        edges = transitionCurves.map { (transition, curve) ->
            val key = keyOf(transition)
            GraphEdge(key, curve, arrow = true, selected = selection == key)
        },
        link = pending?.let { from ->
            val box = onCanvas[from.from] ?: return@let null
            GraphLinkPreview(box.centerX, box.centerY, from.canvasX, from.canvasY)
        },
        minimap = boxes.map { (stateId, box) ->
            GraphMiniMapItem(
                rect = box,
                color = when {
                    selection == AnimatorSelection.State(layerId, stateId) -> AnimatorColors.NodeSelected
                    stateId == ANY_STATE -> AnimatorColors.AnyState
                    else -> AnimatorColors.Edge
                },
                tooltip = if (stateId == ANY_STATE) Lang.Hollowengine.Gui.AnimatorEditor.ANY_STATE_NODE.lang else stateId,
            )
        },
        onBackgroundClick = { onSelect(AnimatorSelection.None) },
        onRelease = ::finishLink,
        onEdgeClick = { edge -> onSelect(edge as AnimatorSelection.Transition) },
        onContextMenu = { pointer, edge ->
            val target = (edge as? AnimatorSelection.Transition)?.let(CanvasMenuTarget::Transition) ?: CanvasMenuTarget.Empty
            menu = CanvasMenu(target, pointer.screenX, pointer.screenY, GraphPoint(pointer.graphX, pointer.graphY))
        },
        onKey = { input ->
            handleKey(document, layerId, controller, selection, onSelect, input.key, input.modifiers) {
                GraphPoint(view.toGraphX(canvas.width / 2f), view.toGraphY(canvas.height / 2f))
            }
        },
        overlay = {
            Row(modifier = Modifier.position(6.px, 6.px).gap(4.px)) {
                IconButton(ResetIcon, Lang.Hollowengine.Gui.AnimatorEditor.RESET_VIEW.lang, iconSize = 11f) { view.reset() }
            }
        },
    ) {
        transitionCurves.forEach { (transition, curve) ->
            // The two links of a pair run side by side in opposite directions, so a label a third of
            // the way along each sits near its own start and the two never land on each other.
            val paired = controller.transitions.any { it.from == transition.to && it.to == transition.from }
            val label = curve.pointAt(if (paired) 0.3f else 0.5f)
            TransitionLabel(
                transition = transition,
                selected = selection == keyOf(transition),
                x = view.toGraphX(label[0]),
                y = view.toGraphY(label[1]),
                onSelect = { onSelect(keyOf(transition)) },
            )
        }

        boxes.forEach { (stateId, box) ->
            val state = controller.state(stateId)
            val anyState = stateId == ANY_STATE
            GraphNode(
                id = "animator-state-$stateId",
                canvasId = AnimatorCanvasId,
                view = view,
                x = box.x,
                y = box.y,
                width = box.width,
                height = box.height,
                selected = selection == AnimatorSelection.State(layerId, stateId),
                tags = listOfNotNull(
                    "animator-state",
                    "any-state".takeIf { anyState },
                    "entry".takeIf { controller.entryState == stateId },
                ),
                onPress = { gesture ->
                    onSelect(AnimatorSelection.State(layerId, stateId))
                    if (gesture.control) {
                        link = PendingLink(stateId, onCanvas.getValue(stateId).centerX, onCanvas.getValue(stateId).centerY)
                    } else {
                        dragOrigin[0] = box.x
                        dragOrigin[1] = box.y
                    }
                },
                onDrag = { gesture ->
                    if (link != null) {
                        link = link?.copy(canvasX = gesture.canvasX, canvasY = gesture.canvasY)
                    } else {
                        document.edit(mergeKey = "move:$layerId/$stateId") {
                            it.withNodeAt(
                                layerId,
                                stateId,
                                GraphPoint(
                                    GraphPreferences.place(dragOrigin[0] + gesture.graphDeltaX),
                                    GraphPreferences.place(dragOrigin[1] + gesture.graphDeltaY),
                                ),
                            )
                        }
                    }
                },
                onRelease = ::finishLink,
                onContextMenu = { screenX, screenY ->
                    onSelect(AnimatorSelection.State(layerId, stateId))
                    menu = CanvasMenu(CanvasMenuTarget.State(stateId), screenX, screenY, GraphPoint(box.x, box.y))
                },
            ) {
                StateNodeContent(
                    stateId = stateId,
                    subtitle = state.subtitle(),
                    playMode = when (state) {
                        is ClipStateSpec -> state.playMode
                        is BlendStateSpec -> state.playMode
                        else -> null
                    },
                    isEntry = controller.entryState == stateId,
                )
            }
        }
    }

    menu?.let { open ->
        CanvasContextMenu(open, controller, layerId, document, view, onSelect) { menu = null }
    }
}

/** The name on top with the entry mark beside it, and under it what the state plays and how. */
@Composable
private fun StateNodeContent(stateId: String, subtitle: String?, playMode: AnimationPlayMode?, isEntry: Boolean) {
    val anyState = stateId == ANY_STATE
    Row(tags = listOf("animator-state-row"), modifier = Modifier.size(100.percent).alignItems(vertical = UiAlign.CENTER)) {
        Image(if (anyState) AnyStateIcon else StateIcon, tags = listOf("animator-state-icon"))
        Text(
            if (anyState) Lang.Hollowengine.Gui.AnimatorEditor.ANY_STATE_NODE.lang else stateId,
            tags = listOf("graph-node-title"),
            modifier = Modifier.size(0.px, UiLength.Auto).grow(1f),
        )
        if (isEntry) Image(PlayIcon, tags = listOf("animator-entry-badge"))
    }
    if (anyState) return
    Row(tags = listOf("animator-state-row"), modifier = Modifier.size(100.percent).alignItems(vertical = UiAlign.CENTER)) {
        Text(subtitle.orEmpty(), tags = listOf("graph-node-subtitle"), modifier = Modifier.size(0.px, UiLength.Auto).grow(1f))
        playMode?.let { Text(it.name.lowercase(), tags = listOf("animator-play-mode")) }
    }
}

@Composable
private fun TransitionLabel(
    transition: AnimationControllerTransitionSpec,
    selected: Boolean,
    x: Float,
    y: Float,
    onSelect: () -> Unit,
) {
    val label = transition.condition.source.ifBlank { Lang.Hollowengine.Gui.AnimatorEditor.ALWAYS.lang }
    Text(
        if (label.length > 20) label.take(19) + "…" else label,
        tags = listOfNotNull("graph-link-label", "selected".takeIf { selected }),
        modifier = Modifier
            .position((x - 24f).px, (y - 7f).px)
            .input(hoverable = true, clickable = true)
            .onClick { event ->
                if (event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) onSelect()
                event.consume()
            },
    )
}

/** The keys the graph answers besides the canvas's own: delete, drop the selection, entry, a new state. */
private fun handleKey(
    document: HollowIdeAnimatorDocument,
    layerId: String,
    controller: AnimationControllerLayerSpec,
    selection: AnimatorSelection,
    onSelect: (AnimatorSelection) -> Unit,
    key: Int,
    modifiers: Int,
    middle: () -> GraphPoint,
): Boolean {
    when {
        HollowKeys.DELETE.matches(key, modifiers) -> {
            when (selection) {
                is AnimatorSelection.State -> document.edit {
                    if (selection.stateId == ANY_STATE) it.withoutAnyState(layerId) else it.withoutState(layerId, selection.stateId)
                }

                is AnimatorSelection.Transition -> document.edit { it.withoutTransition(layerId, selection.from, selection.to) }
                else -> return false
            }
            onSelect(AnimatorSelection.Layer(layerId))
        }

        key == GLFW.GLFW_KEY_ESCAPE -> onSelect(AnimatorSelection.None)

        HollowKeys.ENTRY_STATE.matches(key, modifiers) -> {
            val target = selection as? AnimatorSelection.State ?: return false
            document.edit { it.withEntryState(layerId, target.stateId) }
        }

        HollowKeys.ADD_NODE.matches(key, modifiers) -> {
            val id = freeStateId(controller)
            document.edit { it.withState(layerId, ClipStateSpec(id = id, animation = id), at = middle()) }
            onSelect(AnimatorSelection.State(layerId, id))
        }

        else -> return false
    }
    return true
}

@Composable
private fun CanvasContextMenu(
    menu: CanvasMenu,
    controller: AnimationControllerLayerSpec,
    layerId: String,
    document: HollowIdeAnimatorDocument,
    view: GraphViewState,
    onSelect: (AnimatorSelection) -> Unit,
    onDismiss: () -> Unit,
) {
    ContextMenu(
        id = "animator-canvas-context",
        anchorBounds = UiRect(menu.screenX, menu.screenY, 0f, 0f),
        items = when (val target = menu.target) {
            is CanvasMenuTarget.State -> stateMenu(document, layerId, target.stateId, onSelect)
            is CanvasMenuTarget.Transition -> listOf(UiDropdownItem(Lang.Hollowengine.Gui.AnimatorEditor.DELETE_TRANSITION.lang) {
                document.edit { it.withoutTransition(layerId, target.link.from, target.link.to) }
                onSelect(AnimatorSelection.Layer(layerId))
            })

            CanvasMenuTarget.Empty -> addStateItems(document, layerId, controller, menu.at, onSelect) +
                    UiDropdownItem(Lang.Hollowengine.Gui.AnimatorEditor.RESET_VIEW.lang) { view.reset() } + graphViewItems()
        },
        onExpandedChange = { if (!it) onDismiss() },
    )
}

/** What can be done to one state; the scene window offers the same. */
internal fun stateMenu(
    document: HollowIdeAnimatorDocument,
    layerId: String,
    stateId: String,
    onSelect: (AnimatorSelection) -> Unit,
): List<UiDropdownItem> {
    if (stateId == ANY_STATE) {
        return listOf(UiDropdownItem(Lang.Hollowengine.Gui.AnimatorEditor.DELETE_ANY_STATE.lang) {
            document.edit { it.withoutAnyState(layerId) }
            onSelect(AnimatorSelection.Layer(layerId))
        })
    }
    return listOf(
        UiDropdownItem(Lang.Hollowengine.Gui.AnimatorEditor.MAKE_ENTRY.lang) { document.edit { it.withEntryState(layerId, stateId) } },
        UiDropdownItem(Lang.Hollowengine.Gui.AnimatorEditor.MAKE_ANY_STATE.lang) {
            document.edit { it.withStateAsAnyState(layerId, stateId) }
            onSelect(AnimatorSelection.State(layerId, ANY_STATE))
        },
        UiDropdownItem(Lang.Hollowengine.Gui.AnimatorEditor.DELETE_STATE.lang) {
            document.edit { it.withoutState(layerId, stateId) }
            onSelect(AnimatorSelection.Layer(layerId))
        },
    )
}

/** One item per kind of state that can be made, placed at [at], and the Any State node while there is none. */
internal fun addStateItems(
    document: HollowIdeAnimatorDocument,
    layerId: String,
    controller: AnimationControllerLayerSpec,
    at: GraphPoint,
    onSelect: (AnimatorSelection) -> Unit,
): List<UiDropdownItem> = buildList {
    val kinds = AnimatorStateTypes.all.filter { it.createDefault != null }
    kinds.forEach { type ->
        val create = type.createDefault ?: return@forEach
        val label = if (kinds.size == 1) Lang.Hollowengine.Gui.AnimatorEditor.ADD_STATE.lang else "${Lang.Hollowengine.Gui.AnimatorEditor.ADD_STATE.lang}: ${type.title()}"
        add(UiDropdownItem(label) {
            val id = freeStateId(controller)
            document.edit { it.withState(layerId, create(id), at = at) }
            onSelect(AnimatorSelection.State(layerId, id))
        })
    }
    if (ANY_STATE !in document.animator.nodeLayout(layerId).keys && controller.transitions.none { it.from == ANY_STATE }) {
        add(UiDropdownItem(Lang.Hollowengine.Gui.AnimatorEditor.ADD_ANY_STATE.lang) {
            document.edit { it.withAnyStateAt(layerId, at) }
            onSelect(AnimatorSelection.State(layerId, ANY_STATE))
        })
    }
}

/** Every transition between two placed states with its curve on the canvas; a pair repeated in the file counts once. */
private fun AnimationControllerLayerSpec.transitionCurves(boxes: Map<String, GraphRect>, zoom: Float) =
    transitions.distinctBy { it.from to it.to }.mapNotNull { transition ->
        val from = boxes[transition.from] ?: return@mapNotNull null
        val to = boxes[transition.to] ?: return@mapNotNull null
        if (transition.from == transition.to) return@mapNotNull null

        val twoWay = transitions.any { it.from == transition.to && it.to == transition.from }
        val side = if (twoWay && transition.from > transition.to) -1f else 1f
        val offset = if (twoWay) ParallelOffset * zoom * side else 0f
        transition to GraphCurves.betweenBoxes(from, to, offset, gap = ARROW_SIZE * zoom * 0.5f)
    }

private fun AnimationControllerLayerSpec.state(stateId: String): AnimationControllerStateSpec? =
    states.firstOrNull { it.id == stateId }

private fun AnimationControllerStateSpec?.subtitle(): String? = when (this) {
    null -> null
    is ClipStateSpec -> animation
    is BlendStateSpec -> motions.joinToString(", ") { it.animation }.ifEmpty { kindName() }
    else -> kindName()
}

private fun nodeWidth(stateId: String, subtitle: String?): Float {
    val longest = maxOf(stateId.length, subtitle?.length ?: 0)
    return (18f + longest * 5.4f).coerceIn(NodeMinWidth, NodeMaxWidth)
}

private fun anyStatePosition(
    animator: Animator,
    layerId: String,
    controller: AnimationControllerLayerSpec,
): Map<String, GraphPoint> {
    val placed = animator.nodeAt(layerId, ANY_STATE)
    if (placed == null && controller.transitions.none { it.from == ANY_STATE }) return emptyMap()
    return mapOf(ANY_STATE to (placed ?: GraphPoint(-190f, 0f)))
}

internal fun freeStateId(controller: AnimationControllerLayerSpec): String {
    val taken = controller.states.map { it.id }.toSet()
    var index = taken.size + 1
    while ("state_$index" in taken) index++
    return "state_$index"
}
