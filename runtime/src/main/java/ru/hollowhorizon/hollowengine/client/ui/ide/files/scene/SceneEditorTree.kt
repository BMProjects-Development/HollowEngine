package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import net.minecraft.client.Minecraft
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.client.history.UndoKeys
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.models.internal.rig.SceneGenerators
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.buildClipContextMenu
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxIcons
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.vfxText
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentLabels
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiTreeItem
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.models.ModelArmature
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanel
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.util.*

internal const val SceneRootId = "scene-root"

/**
 * Builds the hierarchical [SceneTarget] for both `.prefab` and `.vfx` documents:
 * root, persistent child nodes, and visible components.
 */
internal fun sceneEditorTreeTarget(state: SceneEditorState, title: String): SceneTarget {
    val document = state.prefabDocument
    val nodesByKey = HashMap<String, SceneObject>()
    val addressesByKey = HashMap<String, SceneAddress>()
    val componentsByKey = HashMap<String, Pair<SceneObject, UUID>>()
    val items = buildList {
        val rootIcon = if (state.isVfxFile) VfxIcons.EFFECT else WorldObjectParts.nodeIcon(document.root)
        val rootSelected = !state.selectionCleared && state.selectedAddress == null || state.selectedAddress == document.root.address && document.root.isUiNode()
        val hasRootChildren = hasVisibleTreeChildren(document.root, isRoot = true)
        add(
            UiTreeItem(
                id = SceneRootId,
                label = title,
                depth = 0,
                payload = null,
                icon = rootIcon,
                hasChildren = hasRootChildren,
                expanded = state.rootExpanded,
                selected = rootSelected,
            ),
        )
        if (state.rootExpanded) {
            appendTreeNode(document.root, isRoot = true, depth = 1, state, nodesByKey, addressesByKey, componentsByKey)
        }
    }

    return SceneTarget(
        id = "scene-${document.root.address}",
        history = document.history,
        items = items,
        onSelect = { id ->
            when (id) {
                null -> state.clearSelection()
                SceneRootId -> state.selectNode(null)
                else -> {
                    val viewOwner = nodesByKey[id]?.takeIf { id?.endsWith("/view-source") == true }
                    val view = viewOwner?.componentOfType<UiSceneView>(true)
                    val comp = componentsByKey[id]
                    if (viewOwner != null && view != null) {
                        state.selectNode(viewOwner.address)
                        val asset = view.source?.location
                        if (asset == null) viewSourceItems(state, viewOwner, view).first().onClick()
                        else IdeInspectorHost.openAsset(asset)
                    } else if (comp != null) {
                        val (owner, compId) = comp
                        state.selectComponent(owner.address, compId)
                    } else {
                        nodesByKey[id]?.let { state.selectNode(it.address) }
                    }
                }
            }
        },
        onToggle = { id ->
            when {
                id == SceneRootId -> state.rootExpanded = !state.rootExpanded
                id in nodesByKey -> if (!state.expanded.add(id)) state.expanded.remove(id)
            }
        },
        menu = { id ->
            when (id) {
                null, SceneRootId -> nodeMenu(state, document.root)
                else -> {
                    val viewOwner = nodesByKey[id]?.takeIf { id.endsWith("/view-source") }
                    val view = viewOwner?.componentOfType<UiSceneView>(true)
                    val comp = componentsByKey[id]
                    if (viewOwner != null && view != null) viewSourceItems(state, viewOwner, view)
                    else if (comp != null) componentMenu(state, comp.first, comp.second)
                    else nodesByKey[id]?.let { nodeMenu(state, it) }.orEmpty()
                }
            }
        },
        onKey = { input -> handleKey(state, input.key, input.modifiers, input.repeat) },
        onMove = { dragged, destination ->
            if (dragged.endsWith("/view-source")) return@SceneTarget false
            val draggedNode = nodesByKey[dragged] ?: return@SceneTarget false
            val targetNode =
                if (destination == SceneRootId) document.root else nodesByKey[destination] ?: return@SceneTarget false
            moveNode(state, draggedNode, targetNode)
        },
        canMove = { dragged, destination ->
            if (dragged.endsWith("/view-source")) return@SceneTarget false
            val draggedNode = nodesByKey[dragged] ?: return@SceneTarget false
            val targetNode =
                if (destination == SceneRootId) document.root else nodesByKey[destination] ?: return@SceneTarget false
            canMoveNode(draggedNode, targetNode)
        },
        canDropAsset = { id, file ->
            val target = if (id == SceneRootId) document.root else nodesByKey[id] ?: return@SceneTarget false
            canDropSceneAsset(target, file)
        },
        onAssetDrop = { id, file ->
            val target = if (id == SceneRootId) document.root else nodesByKey[id] ?: return@SceneTarget false
            dropAsset(state, target, file)
        },
        rowTail = { item ->
            val address = addressesByKey[item.id] ?: return@SceneTarget
            val visible = state.nodeEnabled(address)
            SceneNodeEyeButton("scene-eye-${item.id}", visible) {
                state.setNodeEnabled(address, !visible)
            }
        },
        addMenu = {
            val selected = state.selectedAddress?.let(state.vfxDocument::node) ?: document.root
            val widget = selected.componentOfType<UiWidget>(true)
            if (ComponentHierarchy.childProblem(selected) != null) {
                val siblings = selected.parent?.let { addNodeItems(state, it) }.orEmpty()
                if (widget is UiSceneView) viewSourceItems(state, selected, widget) + siblings else siblings
            } else addNodeItems(state, selected)
        },
    )
}

internal fun visibleTreeComponents(node: SceneObject, isRoot: Boolean): List<Map.Entry<UUID, Any>> {
    val settingsId = if (isRoot) null else VfxBranch.settingsBinding(node)
    val vfxMeshId = if (settingsId == null) null else VfxBranch.renderedMeshBinding(node)
    val inline = node.isUiNode()
    return node.components.entries.filterNot { (id, value) ->
        inline && value.isUiComponent() || value is ModelArmature || id == settingsId || id == vfxMeshId ||
            ComponentRegistry.ofOrNull(value::class)?.codec?.descriptor?.let(ComponentLabels::isHidden) == true
    }
}

private fun hasVisibleTreeChildren(node: SceneObject, isRoot: Boolean): Boolean =
    node.componentOfType<UiSceneView>(true) != null || visibleTreeComponents(node, isRoot).isNotEmpty() || node.children.isNotEmpty()

private fun MutableList<UiTreeItem<Any?>>.appendTreeNode(
    node: SceneObject,
    isRoot: Boolean,
    depth: Int,
    state: SceneEditorState,
    nodesByKey: MutableMap<String, SceneObject>,
    addressesByKey: MutableMap<String, SceneAddress>,
    componentsByKey: MutableMap<String, Pair<SceneObject, UUID>>,
) {
    val nodeKey = if (isRoot) SceneRootId else node.address.keyString()
    node.componentOfType<UiSceneView>(true)?.let { view ->
        val source = view.source?.location
        val id = "$nodeKey/view-source"
        nodesByKey[id] = node
        add(UiTreeItem(
            id = id, label = source?.substringAfterLast('/') ?: surfaceText("view_asset"),
            icon = if (source == null) PartIcons.ADD else PartIcons.NODE,
            depth = depth, payload = null, selected = false,
        ))
    }
    for ((componentId, value) in visibleTreeComponents(node, isRoot)) {
        val compKey = "$nodeKey/$componentId"
        componentsByKey[compKey] = node to componentId
        val selected =
            state.selectedComponent == componentId && (if (isRoot) state.selectedAddress == null || state.selectedAddress == node.address else state.selectedAddress == node.address)
        add(
            UiTreeItem(
                id = compKey,
                label = componentLabel(value),
                depth = depth,
                payload = null,
                icon = componentIcon(value),
                selected = selected,
            ),
        )
    }
    for (child in node.children) {
        val childAddress = child.address
        val childKey = childAddress.keyString()
        nodesByKey[childKey] = child
        addressesByKey[childKey] = childAddress
        val open = childKey in state.expanded
        val visible = state.nodeEnabled(childAddress)
        val icon = child.componentOfType<UiWidget>(true)?.let(::componentIcon)
            ?: VfxBranch.settings(child)?.let(::componentIcon) ?: WorldObjectParts.nodeIcon(child)
        add(
            UiTreeItem(
                id = childKey,
                label = WorldObjectParts.nodeLabel(child),
                depth = depth,
                payload = child,
                icon = icon,
                hasChildren = hasVisibleTreeChildren(child, isRoot = false),
                expanded = open,
                selected = (state.selectedComponent == null || state.selectedComponent?.let(child::component)?.isUiComponent() == true) && state.selectedAddress == childAddress,
                tags = if (visible) emptyList() else listOf("scene-node-hidden"),
            ),
        )
        if (open) appendTreeNode(child, isRoot = false, depth + 1, state, nodesByKey, addressesByKey, componentsByKey)
    }
}

private fun componentMenu(state: SceneEditorState, owner: SceneObject, componentId: UUID): List<UiDropdownItem> =
    listOf(
        UiDropdownItem(
            "hollowengine.gui.rig_editor.remove_attachment".lang,
            mark = UiMenuParts.icon(PartIcons.REMOVE),
            enabled = ComponentHierarchy.removalProblem(owner, componentId) == null,
        ) {
            removeComponent(state, owner, componentId)
        },
    )

private fun addNodeItems(state: SceneEditorState, node: SceneObject): List<UiDropdownItem> = buildList {
    val document = state.prefabDocument
    val isRoot = node === document.root
    val address = if (isRoot) null else node.address

    node.componentOfType<UiSceneView>(true)?.let {
        addAll(viewSourceItems(state, node, it))
        return@buildList
    }
    val path = ComponentPath.of(node)
    if (path.childProblem() != null) return@buildList
    if (isRoot && path.canCreateChild(UiSurface::class.java)) {
        val generators = SceneGenerators.all
        if (generators.isNotEmpty()) {
            add(
                UiDropdownItem(
                    "hollowengine.gui.rig_editor.generate".lang,
                    mark = UiMenuParts.icon(SceneGenerators.DEFAULT_ICON),
                    children = generators.map { entry ->
                        UiDropdownItem(entry.titleKey.lang, mark = UiMenuParts.icon(entry.icon)) {
                            val generated = entry.generator.generate(document.root)
                            if (generated.isNotEmpty()) {
                                state.rootExpanded = true
                                document.applyGenerated(generated)
                            }
                        }
                    },
                ),
            )
        }
    }

    val attachments = mutableListOf<UiDropdownItem>()
    if (path.canCreateChild(UiSurface::class.java)) {
        fun preset(key: String, icon: String, configure: SceneObject.() -> Unit) =
            UiDropdownItem(surfaceText(key), mark = UiMenuParts.icon(icon)) {
                val prefab = Scene(SceneContext.SERVER_DATA).use { scene ->
                    val root = scene.create(key).apply(configure)
                    ScenePrefab.capture(root)
                }
                insertBranch(state, node, prefab.insertion(node, key))
            }
        attachments.add(UiDropdownItem(surfaceText("surface"), mark = UiMenuParts.icon(componentIcon(UiSurface())), children = listOf(
            preset("panel", componentIcon(UiPanel())) {
                attach(UiSurface(SurfaceResolution(640, 360)))
                attach(UiPanel())
            },
            preset("hud", componentIcon(ScreenProjection())) {
                attach(UiSurface())
                attach(ScreenProjection())
            },
            preset("marker", componentIcon(UiMarker())) {
                attach(UiSurface(SurfaceResolution(128, 64)))
                attach(ScreenProjection(audience = SurfaceAudience.Spatial))
                attach(UiMarker())
            },
        )))
    } else if (node.isUiNode()) {
        val widgets = ComponentRegistry.map { it.value }.filter {
            UiWidget::class.java.isAssignableFrom(it.type.java) && path.canCreateChild(it.type.java)
        }
        addAll(componentTypeItems(widgets) { type ->
            val label = ComponentLabels.componentName(type.id, type.codec.descriptor)
            insertWidget(state, node, type.id.path.substringAfterLast('/'), type.create() as UiWidget, label)
        })
        return@buildList
    }

    SceneAssetDrop.pasteCopyItem(node) { insertBranch(state, node, it) }?.let(::add)

    add(
        UiDropdownItem(
            "hollowengine.gui.ide.objects.add_node".lang,
            mark = UiMenuParts.icon(PartIcons.NODE),
        ) {
            val name = generateSequence(1) { it + 1 }.map { "node_$it" }
                .first { candidate -> node.children.none { it.name == candidate } }
            val data = ScenePrefab.empty()
            insertBranch(state, node, SceneEdit.Branch(node.address, name, null, data))
        },
    )

    val effects = vfxNodeDescriptors(path)
    if (effects.isNotEmpty()) attachments.add(
        UiDropdownItem(
            "hollowengine.gui.rig_editor.attach_effect_part".lang,
            mark = UiMenuParts.icon(PartIcons.EFFECT),
            children = componentTypeItems(effects) { descriptor ->
                val spec = runCatching { descriptor.create() as? VfxNodeSpec }.getOrNull() ?: return@componentTypeItems
                state.vfxDocument.addChildNode(address, spec)?.let { created ->
                    state.revealNode(address)
                    state.selectNode(created)
                }
            },
        ),
    )

    val choices = sceneComponentChoices(node, syncOnly = false).filterNot { it is UiWidget || it is UiWidgetModifier }
    if (choices.isNotEmpty() || attachments.isNotEmpty()) {
        add(
            UiDropdownItem(
                "hollowengine.gui.rig_editor.attach".lang,
                mark = UiMenuParts.icon(PartIcons.ADD),
                children = attachments + componentItems(choices) { value ->
                    val id = UUID.randomUUID()
                    val data = SceneComponentData.encode(value, enabled = true) ?: return@componentItems
                    if (document.edit(SceneEdit.Component(node.address, id, null, data))) {
                        state.revealNode(address)
                        state.selectComponent(node.address, id)
                    }
                },
            ),
        )
    }
}

private fun nodeMenu(state: SceneEditorState, node: SceneObject): List<UiDropdownItem> = buildList {
    val document = state.prefabDocument
    val isRoot = node === document.root
    val address = if (isRoot) null else node.address

    addAll(addNodeItems(state, node))

    val activeSession = state.animations.session
    if (activeSession != null && !state.prefabDocument.readOnly) {
        val targetPath = if (isRoot) emptyList() else PrefabOpEditor.relativePath(document.root, node)
        addAll(buildClipContextMenu(activeSession.clips, activeSession.timeline.currentTime, null, targetPath))
    }

    if (!isRoot && address != null) {
        val canEdit = !node.isImported
        val parent = node.parent?.takeIf { it !== document.root }
        val grand = parent?.parent?.takeIf { it !== document.root }
        val grandSiblings = (grand ?: document.root).children
        val siblings = (parent ?: document.root).children
        val authoredSiblings = siblings.filter { !it.isImported }
        val authoredIndex = authoredSiblings.indexOf(node)

        if (canEdit) {
            add(
                UiDropdownItem(
                    vfxText("duplicate"),
                    mark = UiMenuParts.icon(VfxIcons.DUPLICATE),
                    tail = UiMenuParts.shortcut(HollowKeys.DUPLICATE.shortcut),
                    separatorBefore = true,
                ) {
                    state.vfxDocument.duplicateNode(address)?.let(state::selectNode)
                },
            )
            add(
                UiDropdownItem(
                    vfxText("rename"),
                    mark = UiMenuParts.icon(VfxIcons.RENAME),
                    tail = UiMenuParts.shortcut(HollowKeys.RENAME.shortcut),
                ) { focusRename(state, address) },
            )
            add(
                UiDropdownItem(
                    vfxText("move_up"),
                    tail = UiMenuParts.shortcut(HollowKeys.MOVE_UP.shortcut),
                    enabled = authoredIndex > 0,
                    separatorBefore = true,
                ) { state.vfxDocument.shiftNode(address, -1) },
            )
            add(
                UiDropdownItem(
                    vfxText("move_down"),
                    tail = UiMenuParts.shortcut(HollowKeys.MOVE_DOWN.shortcut),
                    enabled = authoredIndex in 0 until authoredSiblings.lastIndex,
                ) { state.vfxDocument.shiftNode(address, 1) },
            )
            add(
                UiDropdownItem(
                    vfxText("move_out"),
                    enabled = parent != null && canMoveNode(node, grand ?: state.root),
                ) {
                    val targetParent = parent ?: return@UiDropdownItem
                    val grandAuthored = grandSiblings.filter { !it.isImported }
                    val at = grandAuthored.indexOf(targetParent).let { if (it >= 0) it + 1 else grandAuthored.size }
                    state.relocate(node, (grand ?: state.root).address.child(node.name)) {
                        state.vfxDocument.moveNode(address, grand?.address, at)
                    }
                },
            )
            add(
                UiDropdownItem(
                    "hollowengine.gui.ide.objects.remove_node".lang,
                    mark = UiMenuParts.icon(PartIcons.REMOVE),
                    tail = UiMenuParts.shortcut(HollowKeys.DELETE.shortcut),
                    separatorBefore = true,
                ) { removeNode(state, node) },
            )
        }
    }
}

internal fun insertBranch(state: SceneEditorState, owner: SceneObject, edit: SceneEdit.Branch): Boolean {
    if (!state.prefabDocument.edit(edit)) return false
    state.revealNode(if (owner === state.root) null else owner.address)
    state.selectNode(edit.target.child(edit.name))
    return true
}

private fun dropAsset(state: SceneEditorState, target: SceneObject, file: HollowIdeFileDrag): Boolean {
    if (!canDropSceneAsset(target, file)) return false
    if (target.isUiNode()) return dropUiAsset(state, target, file)
    val edit = SceneAssetDrop.mountInsertion(file, target) ?: return false
    return insertBranch(state, target, edit)
}

internal fun removeComponent(state: SceneEditorState, owner: SceneObject, componentId: UUID): Boolean {
    state.ui.cancel()
    val edit = SceneEdit.Component(owner.address, componentId, owner.editComponentData(componentId, false), null)
    if (!state.prefabDocument.edit(edit)) return false
    state.selectNode(if (owner === state.root) null else owner.address)
    return true
}

private fun removeNode(state: SceneEditorState, node: SceneObject): Boolean {
    state.ui.cancel()
    val parent = node.parent ?: return false
    if (node.isImported) return false
    val edit = SceneEdit.Branch(parent.address, node.name, node.editBranchData(false), null)
    if (!state.prefabDocument.edit(edit)) return false
    state.selectNode(if (parent === state.root) null else parent.address)
    return true
}

private fun canMoveNode(node: SceneObject, targetParent: SceneObject): Boolean {
    if (targetParent.hasEnabledComponent<UiSceneView>()) {
        return node.sceneSource != null && !node.isUiNode() && !targetParent.isInBranch(node)
    }
    if (node.isImported || node.parent == null || node.parent === targetParent) return false
    if (generateSequence(targetParent) { it.parent }.any { it === node }) return false
    return targetParent.children.none { it.name == node.name } && ComponentHierarchy.placementProblem(node, targetParent) == null
}

private fun moveNode(state: SceneEditorState, node: SceneObject, targetParent: SceneObject): Boolean {
    if (!canMoveNode(node, targetParent)) return false
    targetParent.componentOfType<UiSceneView>()?.let { view ->
        setViewSource(state, targetParent, view, node.sceneSource?.location)
        return true
    }
    val parentAddress = node.parent?.address ?: return false
    val address = node.address
    val nextAddress = targetParent.address.child(node.name)
    if (!state.relocate(node, nextAddress) {
            state.prefabDocument.edit(SceneEdit.Move(address, parentAddress, targetParent.address))
        }) return false
    state.revealNode(if (targetParent === state.root) null else targetParent.address)
    return true
}

private fun handleKey(state: SceneEditorState, key: Int, modifiers: Int, repeat: Boolean): Boolean {
    if (!repeat && UndoKeys.handle(state.prefabDocument.history, key, modifiers)) return true
    val selectedAddress = state.selectedAddress ?: return false
    val node = state.vfxDocument.node(selectedAddress) ?: return false
    val componentId = state.selectedComponent
    if (componentId != null && node.component(componentId)?.isUiComponent() != true) {
        return !repeat && HollowKeys.DELETE.matches(key, modifiers) && removeComponent(state, node, componentId)
    }
    val canEdit = node !== state.root && !node.isImported
    return when {
        !repeat && HollowKeys.DELETE.matches(key, modifiers) && canEdit -> removeNode(state, node)
        HollowKeys.RENAME.matches(key, modifiers) && canEdit -> focusRename(state, selectedAddress).let { true }
        HollowKeys.DUPLICATE.matches(
            key,
            modifiers
        ) && !repeat && canEdit -> state.vfxDocument.duplicateNode(selectedAddress)?.let(state::selectNode)
            .let { true }

        HollowKeys.MOVE_UP.matches(key, modifiers) && canEdit -> state.vfxDocument.shiftNode(
            selectedAddress,
            -1
        ).let { true }

        HollowKeys.MOVE_DOWN.matches(key, modifiers) && canEdit -> state.vfxDocument.shiftNode(
            selectedAddress,
            1
        ).let { true }

        else -> false
    }
}

private fun focusRename(state: SceneEditorState, address: SceneAddress) {
    state.selectNode(address)
    Minecraft.getInstance().execute { HollowIdeOverlay.focusSurface("scene-node-name-${address.keyString()}") }
}
