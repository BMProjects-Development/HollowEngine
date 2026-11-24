package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import net.minecraft.client.Minecraft
import ru.hollowhorizon.hollowengine.client.history.UndoKeys
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOverlay
import ru.hollowhorizon.hollowengine.client.ui.ide.SceneTarget
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.SegmentLane
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.playbackText
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiTreeItem
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.SceneEdit
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.editBranchData
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeTypes

/** The id of the row that stands for the effect itself, above its nodes. */
internal const val VfxRootId = "vfx-root"

/**
 * The node tree as the scene window shows it: the effect as the root, its nodes under it.
 */
internal fun vfxSceneTarget(document: HollowIdeVfxDocument, state: VfxEditorState, title: String) = SceneTarget(
    id = "vfx-nodes",
    history = document.history,
    items = buildList {
        val nodes = VfxBranch.children(document.root)
        val timeline = document.effect.timeline
        add(laneItem(VfxEventsId, "${playbackText("events")}  ●${timeline.events.size}", EventsIcon, state))
        add(laneItem(VfxSectionsId, "${playbackText("sections")}  ●${timeline.sections.size}", SectionsIcon, state))
        add(
            UiTreeItem(
                id = VfxRootId,
                label = title,
                depth = 0,
                payload = null,
                icon = VfxIcons.EFFECT,
                hasChildren = nodes.isNotEmpty(),
                expanded = state.rootExpanded,
                selected = state.selected == null && state.selectedLane == null,
            )
        )
        if (state.rootExpanded) appendNodes(
            nodes,
            document.effect.walk().associateBy { it.id },
            state.expanded,
            state.selected,
            depth = 1
        )
    },
    onSelect = { id ->
        when (id) {
            VfxEventsId -> state.selectLane(id, state.session.playback.eventLane)
            VfxSectionsId -> state.selectLane(id, state.session.playback.sectionLane)
            else -> state.select(id.takeUnless { it == VfxRootId })
        }
    },
    onToggle = { id ->
        when (id) {
            VfxRootId -> state.rootExpanded = !state.rootExpanded
            in state.expanded -> state.expanded.remove(id)
            else -> state.expanded.add(id)
        }
    },
    hint = vfxText("no_nodes").takeIf { document.effect.nodes.isEmpty() },
    menu = { id ->
        val playback = state.session.playback
        val time = state.session.timeline.currentTime
        when (id) {
            VfxEventsId -> listOf(UiDropdownItem(playbackText("add_event")) { playback.addEvent(time) })
            VfxSectionsId -> listOf(UiDropdownItem(playbackText("add_section")) { playback.addSection(time) })
            else -> vfxNodeMenu(document, state, id.takeUnless { it == VfxRootId })
        }
    },
    onKey = { input -> handleVfxNodeKey(document, state, input.key, input.modifiers, input.repeat) },
    onMove = { dragged, target -> move(document, state, dragged, target.takeUnless { it == VfxRootId }) },
    canMove = { dragged, target -> canMove(document, dragged, target) },
)

/** The events and the sections of the timeline as objects of the scene, picked like nodes, which open their lanes. */
private const val VfxEventsId = "vfx-events"
private const val VfxSectionsId = "vfx-sections"
private val LaneItems = setOf(VfxEventsId, VfxSectionsId)
private const val EventsIcon = "hollowengine:textures/gui/icons/timeline/key_add.svg"
private const val SectionsIcon = "hollowengine:textures/gui/icons/loops.svg"

private fun laneItem(id: String, label: String, icon: String, state: VfxEditorState) = UiTreeItem<Any?>(
    id = id,
    label = label,
    depth = 0,
    payload = null,
    icon = icon,
    hasChildren = false,
    expanded = false,
    selected = state.selectedLane == id,
)

/** Picks the lane row [id] of the scene, which stands for [lane], in place of a node. */
private fun VfxEditorState.selectLane(id: String, lane: SegmentLane) {
    select(null)
    selectedLane = id
    session.selectLane(lane)
}

private fun MutableList<UiTreeItem<Any?>>.appendNodes(
    nodes: List<SceneObject>,
    settings: Map<String, VfxNodeSpec>,
    expanded: List<String>,
    selected: String?,
    depth: Int,
) {
    nodes.forEach { node ->
        val id = VfxBranch.alias(node)
        val spec = settings[id]
        val children = VfxBranch.children(node)
        add(
            UiTreeItem(
                id = id,
                label = if (node.enabled) node.name else "${node.name} (${vfxText("off")})",
                depth = depth,
                payload = node,
                icon = spec?.let(VfxNodeTypes::of)?.icon,
                hasChildren = children.isNotEmpty(),
                expanded = id in expanded,
                selected = id == selected,
            )
        )
        if (children.isNotEmpty() && id in expanded) appendNodes(children, settings, expanded, selected, depth + 1)
    }
}

/** How a node is named in a tree, with a mark when it is switched off. */
internal fun VfxNodeSpec.treeLabel(): String = if (enabled) name else "$name (${vfxText("off")})"

/** What a right click offers: adding under the node (or the effect), and what can be done to the node. */
internal fun vfxNodeMenu(document: VfxEditing, state: VfxNodeSelection, id: String?): List<UiDropdownItem> {
    val add = UiDropdownItem(
        vfxText(if (id == null) "add_node" else "add_child"),
        mark = UiMenuParts.icon(VfxIcons.ADD),
        children = VfxNodeTypes.all.mapNotNull { type ->
            val create = type.createDefault ?: return@mapNotNull null
            UiDropdownItem(type.titleKey.lang, mark = UiMenuParts.icon(type.icon)) {
                add(
                    document,
                    state,
                    id,
                    create()
                )
            }
        },
    )
    val node = id?.let(document.effect::node) ?: return listOf(add)

    val parent = document.effect.parentOf(node.id)
    val grand = parent?.let { document.effect.parentOf(it.id) }
    val grandSiblings = grand?.children ?: document.effect.nodes
    val siblings = parent?.children ?: document.effect.nodes
    val index = siblings.indexOfFirst { it.id == node.id }
    return listOf(
        add,
        UiDropdownItem(
            vfxText("duplicate"),
            mark = UiMenuParts.icon(VfxIcons.DUPLICATE),
            tail = UiMenuParts.shortcut(HollowKeys.DUPLICATE.shortcut),
            separatorBefore = true
        ) {
            duplicate(document, state, node.id)
        },
        UiDropdownItem(
            vfxText("rename"),
            enabled = document.canEditStructure(node.id),
            mark = UiMenuParts.icon(VfxIcons.RENAME),
            tail = UiMenuParts.shortcut(HollowKeys.RENAME.shortcut)
        ) { rename(state, node.id) },
        UiDropdownItem(vfxText(if (node.enabled) "disable" else "enable"), mark = UiMenuParts.icon(VfxIcons.TOGGLE)) {
            document.replace(node.withCommon(enabled = !node.enabled))
        },
        UiDropdownItem(
            vfxText("move_up"),
            tail = UiMenuParts.shortcut(HollowKeys.MOVE_UP.shortcut),
            enabled = document.canEditStructure(node.id) && index > 0,
            separatorBefore = true
        ) {
            document.edit { it.withShifted(node.id, -1) }
        },
        UiDropdownItem(
            vfxText("move_down"),
            tail = UiMenuParts.shortcut(HollowKeys.MOVE_DOWN.shortcut),
            enabled = document.canEditStructure(node.id) && index < siblings.lastIndex
        ) {
            document.edit { it.withShifted(node.id, 1) }
        },
        UiDropdownItem(
            vfxText("move_out"),
            enabled = document.canEditStructure(node.id) && parent != null && grandSiblings.none { it.name == node.name }
        ) {
            val targetParent = parent ?: return@UiDropdownItem
            val at = grandSiblings.indexOfFirst { it.id == targetParent.id } + 1
            document.edit { it.withMoved(node.id, grand?.id, at) }
        },
        UiDropdownItem(
            vfxText("remove_node"),
            enabled = document.canEditStructure(node.id),
            mark = UiMenuParts.icon(VfxIcons.REMOVE),
            tail = UiMenuParts.shortcut(HollowKeys.DELETE.shortcut),
            separatorBefore = true
        ) {
            remove(document, state, node.id)
        },
    )
}

/** Undo and redo, and what the menu of the selected node offers by key. */
internal fun handleVfxNodeKey(
    document: VfxEditing,
    state: VfxNodeSelection,
    key: Int,
    modifiers: Int,
    repeat: Boolean,
): Boolean {
    if (!repeat && UndoKeys.handle(document.history, key, modifiers)) return true
    val id = state.selected ?: return false
    return when {
        HollowKeys.DELETE.matches(key, modifiers) && document.canEditStructure(id) -> remove(document, state, id).let { true }
        HollowKeys.RENAME.matches(key, modifiers) && document.canEditStructure(id) -> rename(state, id).let { true }
        HollowKeys.DUPLICATE.matches(key, modifiers) && !repeat -> duplicate(document, state, id).let { true }
        HollowKeys.MOVE_UP.matches(key, modifiers) && document.canEditStructure(id) -> document.edit { it.withShifted(id, -1) }.let { true }
        HollowKeys.MOVE_DOWN.matches(key, modifiers) && document.canEditStructure(id) -> document.edit { it.withShifted(id, 1) }.let { true }
        else -> false
    }
}

private fun add(document: VfxEditing, state: VfxNodeSelection, parent: String?, node: VfxNodeSpec) {
    document.edit { it.withChild(parent, node) }
    state.reveal(parent)
    state.select(node.id)
}

private fun duplicate(document: VfxEditing, state: VfxNodeSelection, id: String) {
    var created: String? = null
    document.edit { effect ->
        val (next, copy) = effect.withDuplicate(id) ?: return@edit effect
        created = copy
        next
    }
    created?.let(state::select)
}

private fun remove(document: VfxEditing, state: VfxNodeSelection, id: String) {
    val parent = document.effect.parentOf(id)?.id
    if (document is HollowIdeVfxDocument) {
        val node = document.node(id) ?: return
        val owner = node.parent ?: return
        val childId = node.createdId ?: return
        if (!document.editScene(SceneEdit.Branch(owner.address, childId, node.editBranchData(false), null))) return
    } else document.edit { it.withoutNode(id) }
    state.select(parent)
}

private fun canMove(document: HollowIdeVfxDocument, dragged: String, target: String): Boolean {
    if (dragged in LaneItems || target in LaneItems) return false
    if (target != VfxRootId && document.effect.isWithin(target, dragged)) return false
    val node = document.node(dragged)?.takeIf { it.createdId != null } ?: return false
    val next = if (target == VfxRootId) document.root else document.node(target) ?: return false
    if (node.parent === next) return false
    return next.children.none { it.name == node.name }
}

private fun move(document: HollowIdeVfxDocument, state: VfxEditorState, dragged: String, target: String?): Boolean {
    val node = document.node(dragged) ?: return false
    val previous = node.parent ?: return false
    val next = if (target == null) document.root else document.node(target) ?: return false
    if (!document.editScene(SceneEdit.Move(node.address, previous.address, next.address))) return false
    state.reveal(target)
    state.select(dragged)
    return true
}

/** Selects the node and puts the caret into its name in the inspector. */
private fun rename(state: VfxNodeSelection, id: String) {
    state.select(id)
    Minecraft.getInstance().execute { HollowIdeOverlay.focusSurface("vfx-node-name-$id") }
}
