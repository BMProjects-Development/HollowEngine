package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import net.minecraft.client.Minecraft
import ru.hollowhorizon.hollowengine.client.history.UndoKeys
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOverlay
import ru.hollowhorizon.hollowengine.client.ui.ide.SceneTarget
import ru.hollowhorizon.hollowengine.client.ui.ide.componentIcon
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.SegmentLane
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.playbackText
import ru.hollowhorizon.hollowengine.client.ui.ide.vfxNodeDescriptors
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentLabels
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiTreeItem
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneEdit
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeSpec
import ru.hollowhorizon.hollowengine.common.vfx.keyString

/** The id of the row that stands for the effect itself, above its nodes. */
internal const val VfxRootId = "vfx-root"

/**
 * The node tree as the scene window shows it: the effect as the root, its nodes under it.
 */
internal fun vfxSceneTarget(document: HollowIdeVfxDocument, state: VfxEditorState, title: String): SceneTarget {
    val addressesByKey = HashMap<String, SceneAddress>()
    val timeline = document.timelineSpec()
    val nodes = VfxBranch.children(document.root)
    val items = buildList {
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
                selected = state.selectedAddress == null && state.selectedLane == null,
            )
        )
        if (state.rootExpanded) {
            appendNodes(nodes, state.expanded, state.selectedAddress, depth = 1, addressesByKey)
        }
    }
    return SceneTarget(
        id = "vfx-nodes",
        history = document.history,
        items = items,
        onSelect = { id ->
            when (id) {
                VfxEventsId -> state.selectLane(id, state.session.playback.eventLane)
                VfxSectionsId -> state.selectLane(id, state.session.playback.sectionLane)
                VfxRootId -> state.selectAddress(null)
                else -> addressesByKey[id]?.let(state::selectAddress)
            }
        },
        onToggle = { id ->
            if (id == VfxRootId) {
                state.rootExpanded = !state.rootExpanded
            } else {
                val address = addressesByKey[id] ?: return@SceneTarget
                if (address in state.expanded) state.expanded.remove(address) else state.expanded.add(address)
            }
        },
        hint = vfxText("no_nodes").takeIf { nodes.isEmpty() },
        menu = { id ->
            val playback = state.session.playback
            val time = state.session.timeline.currentTime
            when (id) {
                VfxEventsId -> listOf(UiDropdownItem(playbackText("add_event")) { playback.addEvent(time) })
                VfxSectionsId -> listOf(UiDropdownItem(playbackText("add_section")) { playback.addSection(time) })
                VfxRootId -> vfxSceneMenu(document, state, null)
                else -> addressesByKey[id]?.let { vfxSceneMenu(document, state, it) }.orEmpty()
            }
        },
        onKey = { input -> handleVfxSceneKey(document, state, input.key, input.modifiers, input.repeat) },
        onMove = { dragged, target ->
            val draggedAddress = addressesByKey[dragged] ?: return@SceneTarget false
            val targetAddress = if (target == VfxRootId) null else addressesByKey[target] ?: return@SceneTarget false
            moveAddress(document, state, draggedAddress, targetAddress)
        },
        canMove = { dragged, target ->
            val draggedAddress = addressesByKey[dragged] ?: return@SceneTarget false
            val targetAddress = if (target == VfxRootId) null else addressesByKey[target] ?: return@SceneTarget false
            canMoveAddress(document, draggedAddress, targetAddress)
        },
    )
}

/** The events and the sections of the timeline as objects of the scene, picked like nodes, which open their lanes. */
private const val VfxEventsId = "vfx-events"
private const val VfxSectionsId = "vfx-sections"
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
    selectAddress(null)
    selectedLane = id
    session.selectLane(lane)
}

private fun MutableList<UiTreeItem<Any?>>.appendNodes(
    nodes: List<SceneObject>,
    expanded: List<SceneAddress>,
    selected: SceneAddress?,
    depth: Int,
    addressesByKey: MutableMap<String, SceneAddress>,
) {
    nodes.forEach { node ->
        val address = node.address
        val key = address.keyString()
        addressesByKey[key] = address
        val icon = VfxBranch.settings(node)?.let(::componentIcon) ?: VfxIcons.GROUP
        val children = VfxBranch.children(node)
        add(
            UiTreeItem(
                id = key,
                label = if (node.enabled) node.name else "${node.name} (${vfxText("off")})",
                depth = depth,
                payload = node,
                icon = icon,
                hasChildren = children.isNotEmpty(),
                expanded = address in expanded,
                selected = address == selected,
            )
        )
        if (children.isNotEmpty() && address in expanded) {
            appendNodes(children, expanded, selected, depth + 1, addressesByKey)
        }
    }
}

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
private fun vfxSceneMenu(
    document: HollowIdeVfxDocument,
    state: VfxEditorState,
    address: SceneAddress?,
): List<UiDropdownItem> {
    val addGroup = UiDropdownItem(
        "hollowengine.gui.vfx.node_group".lang,
        mark = UiMenuParts.icon(VfxIcons.GROUP),
    ) {
        document.addGroupNode(address)?.let { created ->
            state.revealAddress(address)
            state.selectAddress(created)
        }
    }
    val addChoices = listOf(addGroup) + vfxNodeDescriptors().map { descriptor ->
        val label = ComponentLabels.componentName(descriptor.id, descriptor.serializer.descriptor)
        val icon = ComponentLabels.componentIcon(descriptor.serializer.descriptor) ?: VfxIcons.GROUP
        UiDropdownItem(label, mark = UiMenuParts.icon(icon)) {
            val spec = runCatching { descriptor.create() as? VfxNodeSpec }.getOrNull() ?: return@UiDropdownItem
            document.addChildNode(address, spec)?.let { created ->
                state.revealAddress(address)
                state.selectAddress(created)
            }
        }
    }
    val add = UiDropdownItem(
        vfxText(if (address == null) "add_node" else "add_child"),
        mark = UiMenuParts.icon(VfxIcons.ADD),
        children = addChoices,
    )
    val node = address?.let(document::node) ?: return listOf(add)
    val canEdit = document.canEditStructure(address)
    val parent = node.parent?.takeIf { it !== document.root }
    val grand = parent?.parent?.takeIf { it !== document.root }
    val grandSiblings = VfxBranch.children(grand ?: document.root)
    val siblings = VfxBranch.children(parent ?: document.root)
    val authoredSiblings = siblings.filter { it.createdId != null }
    val authoredIndex = authoredSiblings.indexOf(node)
    return listOf(
        add,
        UiDropdownItem(
            vfxText("duplicate"),
            mark = UiMenuParts.icon(VfxIcons.DUPLICATE),
            tail = UiMenuParts.shortcut(HollowKeys.DUPLICATE.shortcut),
            separatorBefore = true,
        ) {
            document.duplicateNode(address)?.let(state::selectAddress)
        },
        UiDropdownItem(
            vfxText("rename"),
            enabled = canEdit,
            mark = UiMenuParts.icon(VfxIcons.RENAME),
            tail = UiMenuParts.shortcut(HollowKeys.RENAME.shortcut),
        ) { renameAddress(state, address) },
        UiDropdownItem(vfxText(if (node.enabled) "disable" else "enable"), mark = UiMenuParts.icon(VfxIcons.TOGGLE)) {
            document.editScene(SceneEdit.Enable(address, node.enabled, !node.enabled))
        },
        UiDropdownItem(
            vfxText("move_up"),
            tail = UiMenuParts.shortcut(HollowKeys.MOVE_UP.shortcut),
            enabled = canEdit && authoredIndex > 0,
            separatorBefore = true,
        ) { document.shiftNode(address, -1) },
        UiDropdownItem(
            vfxText("move_down"),
            tail = UiMenuParts.shortcut(HollowKeys.MOVE_DOWN.shortcut),
            enabled = canEdit && authoredIndex in 0 until authoredSiblings.lastIndex,
        ) { document.shiftNode(address, 1) },
        UiDropdownItem(
            vfxText("move_out"),
            enabled = canEdit && parent != null && grandSiblings.none { it.name == node.name },
        ) {
            val targetParent = parent ?: return@UiDropdownItem
            val grandAuthored = grandSiblings.filter { it.createdId != null }
            val at = grandAuthored.indexOf(targetParent).let { if (it >= 0) it + 1 else grandAuthored.size }
            document.moveNode(address, grand?.address, at)
        },
        UiDropdownItem(
            vfxText("remove_node"),
            enabled = canEdit,
            mark = UiMenuParts.icon(VfxIcons.REMOVE),
            tail = UiMenuParts.shortcut(HollowKeys.DELETE.shortcut),
            separatorBefore = true,
        ) {
            val nextSelection = node.parent?.takeIf { it !== document.root }?.address
            if (document.removeNode(address)) state.selectAddress(nextSelection)
        },
    )
}

private fun handleVfxSceneKey(
    document: HollowIdeVfxDocument,
    state: VfxEditorState,
    key: Int,
    modifiers: Int,
    repeat: Boolean,
): Boolean {
    if (!repeat && UndoKeys.handle(document.history, key, modifiers)) return true
    val address = state.selectedAddress ?: return false
    val node = document.node(address) ?: return false
    val canEdit = document.canEditStructure(address)
    return when {
        HollowKeys.DELETE.matches(key, modifiers) && canEdit -> {
            val nextSelection = node.parent?.takeIf { it !== document.root }?.address
            if (document.removeNode(address)) state.selectAddress(nextSelection)
            true
        }

        HollowKeys.RENAME.matches(key, modifiers) && canEdit -> renameAddress(state, address).let { true }
        HollowKeys.DUPLICATE.matches(key, modifiers) && !repeat ->
            document.duplicateNode(address)?.let(state::selectAddress).let { true }

        HollowKeys.MOVE_UP.matches(key, modifiers) && canEdit -> document.shiftNode(address, -1).let { true }
        HollowKeys.MOVE_DOWN.matches(key, modifiers) && canEdit -> document.shiftNode(address, 1).let { true }
        else -> false
    }
}

private fun canMoveAddress(document: HollowIdeVfxDocument, dragged: SceneAddress, target: SceneAddress?): Boolean {
    val node = document.node(dragged)?.takeIf { it.createdId != null } ?: return false
    val next = if (target == null) document.root else document.node(target) ?: return false
    if (node.parent === next) return false
    var ancestor: SceneObject? = next
    while (ancestor != null) {
        if (ancestor === node) return false
        ancestor = ancestor.parent
    }
    return next.children.none { it.name == node.name }
}

private fun moveAddress(
    document: HollowIdeVfxDocument,
    state: VfxEditorState,
    dragged: SceneAddress,
    target: SceneAddress?,
): Boolean {
    if (!document.moveNode(dragged, target)) return false
    state.revealAddress(target)
    state.selectAddress(dragged)
    return true
}

private fun renameAddress(state: VfxEditorState, address: SceneAddress) {
    state.selectAddress(address)
    Minecraft.getInstance().execute { HollowIdeOverlay.focusSurface("vfx-node-name-${address.keyString()}") }
}
