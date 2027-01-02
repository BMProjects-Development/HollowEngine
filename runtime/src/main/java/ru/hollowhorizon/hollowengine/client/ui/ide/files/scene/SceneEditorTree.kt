package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import net.minecraft.client.Minecraft
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.client.history.UndoKeys
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.models.internal.rig.SceneGenerators
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.buildClipContextMenu
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxIcons
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentLabels
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanel
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.util.*
import ru.hollowhorizon.hollowengine.generated.Lang

internal const val SceneRootId = "scene-root"
internal const val ParticipantsId = "scene-participants"

/**
 * Builds the hierarchical [SceneTarget] for both `.prefab` and `.vfx` documents:
 * root, persistent child nodes, and visible components.
 */
internal fun sceneEditorTreeTarget(state: SceneEditorState, title: String): SceneTarget {
    val document = state.prefabDocument
    val visible = SceneTreeRows(state, title)
    val full = lazy { SceneTreeRows(state, title, expandAll = true) }
    fun rows() = if (full.isInitialized()) full.value else visible

    return SceneTarget(
        id = "scene-${state.assetPath.ifBlank { document.root.address.toString() }}",
        readOnly = document.readOnly,
        history = document.history,
        items = visible.items,
        search = { query -> if (query.isBlank()) visible.items else full.value.search(query.trim()) },
        onSelect = { id ->
            when (id) {
                null -> state.clearSelection()
                SceneRootId -> state.selectNode(null)
                ParticipantsId -> Unit
                else -> {
                    rows().participants[id]?.let { (address, component) ->
                        if (component == null) state.selectNode(address) else state.selectComponent(address, component)
                        return@SceneTarget
                    }
                    val comp = rows().components[id]
                    if (comp != null) {
                        val (owner, compId) = comp
                        state.selectComponent(owner.ownerAddress, compId)
                    } else {
                        rows().nodes[id]?.let { state.selectNode(it.address) }
                    }
                }
            }
        },
        onToggle = { id ->
            when {
                id == SceneRootId -> state.rootExpanded = !state.rootExpanded
                id == ParticipantsId || id in rows().participants || id in rows().nodes ->
                    if (!state.expanded.add(id)) state.expanded.remove(id)
            }
        },
        menu = { id ->
            when (id) {
                null, SceneRootId -> nodeMenu(state, document.root)
                ParticipantsId -> participantMenu(state, null)
                in rows().participants -> participantMenu(state, rows().participants[id]?.first)
                else -> {
                    val comp = rows().components[id]
                    if (comp != null) componentMenu(state, comp.first, comp.second)
                    else rows().nodes[id]?.let { nodeMenu(state, it) }.orEmpty()
                }
            }
        },
        onKey = { input -> handleKey(state, input.key, input.modifiers, input.repeat) },
        onMove = { dragged, destination ->
            val draggedNode = rows().nodes[dragged] ?: return@SceneTarget false
            val targetNode =
                if (destination == SceneRootId) document.root else rows().nodes[destination] ?: return@SceneTarget false
            moveNode(state, draggedNode, targetNode)
        },
        canMove = { dragged, destination ->
            val draggedNode = rows().nodes[dragged] ?: return@SceneTarget false
            val targetNode =
                if (destination == SceneRootId) document.root else rows().nodes[destination] ?: return@SceneTarget false
            canMoveNode(draggedNode, targetNode)
        },
        canDropAsset = { id, file ->
            val target = if (id == SceneRootId) document.root else rows().nodes[id] ?: return@SceneTarget false
            canDropSceneAsset(target, file)
        },
        onAssetDrop = { id, file ->
            val target = if (id == SceneRootId) document.root else rows().nodes[id] ?: return@SceneTarget false
            dropAsset(state, target, file)
        },
        rowTail = { item ->
            val address = (item.payload as? SceneObject)?.takeUnless { it.isRemoved }?.address ?: return@SceneTarget
            val visible = state.nodeEnabled(address)
            SceneNodeEyeButton("scene-eye-${item.id}", visible) {
                state.setNodeEnabled(address, !visible)
            }
        },
        addMenu = {
            if (state.selectedAddress?.isExternal == true) return@SceneTarget participantMenu(state, state.selectedAddress)
            val selected = state.selectedAddress?.let(state.vfxDocument::node) ?: document.root
            if (ComponentHierarchy.childProblem(selected) != null) {
                selected.parent?.let { addNodeItems(state, it) }.orEmpty()
            } else addNodeItems(state, selected)
        },
    )
}

private fun componentMenu(state: SceneEditorState, owner: ComponentOwner, componentId: UUID): List<UiDropdownItem> =
    listOf(
        UiDropdownItem(
            Lang.Hollowengine.Gui.RigEditor.REMOVE_ATTACHMENT.lang,
            mark = UiMenuParts.icon(PartIcons.REMOVE),
            enabled = ComponentHierarchy.removalProblem(owner, componentId) == null,
        ) {
            removeComponent(state, owner, componentId)
        },
    )

private fun addNodeItems(state: SceneEditorState, node: SceneObject): List<UiDropdownItem> = buildList {
    val document = state.prefabDocument
    val isRoot = node === document.root
    if (isRoot) addAll(participantMenu(state, null))
    val address = if (isRoot) null else node.address

    val path = ComponentPath.of(node)
    if (path.childProblem() != null) return@buildList
    if (isRoot && path.canCreateChild(UiSurface::class.java)) {
        val generators = SceneGenerators.all
        if (generators.isNotEmpty()) {
            add(
                UiDropdownItem(
                    Lang.Hollowengine.Gui.RigEditor.GENERATE.lang,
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
        fun preset(key: String, icon: String, components: () -> List<ComponentConfig>) =
            UiDropdownItem(surfaceText(key), mark = UiMenuParts.icon(icon)) {
                val prefab = ScenePrefab.of(ops = components().map { it.operation() })
                insertBranch(state, node, prefab.insertion(node, key))
            }
        fun surface(width: Int, height: Int) =
            ComponentConfig.of<UiSurface>().with("resolution", SurfaceResolution(width, height))
        val surfaces = buildList {
            add(preset("panel", componentIcon(UiPanel::class)) {
                listOf(surface(640, 360), ComponentConfig.of<UiPanel>())
            })
            if (path.canCreateChild(ScreenProjection::class.java)) {
                add(preset("hud", componentIcon(ScreenProjection::class)) {
                    listOf(ComponentConfig.of<UiSurface>(), ComponentConfig.of<ScreenProjection>())
                })
                add(preset("marker", componentIcon(UiMarker::class)) {
                    listOf(surface(128, 64), ComponentConfig.of<ScreenProjection>().with("audience", SurfaceAudience.Spatial),
                        ComponentConfig.of<UiMarker>())
                })
            }
        }
        attachments.add(UiDropdownItem(Lang.Hollowengine.Gui.SceneUi.SURFACE.lang, mark = UiMenuParts.icon(componentIcon(UiSurface::class)), children = surfaces))
    } else if (node.isUiNode()) {
        val widgets = ComponentRegistry.map { it.value }.filter {
            UiWidget::class.java.isAssignableFrom(it.type.java) && path.canCreateChild(it.type.java)
        }
        addAll(componentTypeItems(widgets) { type ->
            val label = ComponentLabels.componentName(type.id, type.codec.descriptor)
            insertWidget(state, node, type.id.path.substringAfterLast('/'), ComponentConfig(type), label)
        })
        if (path.canCreateChild(UiBox::class.java)) {
            for (template in state.animations.embedded?.widgetTemplates.orEmpty()) {
                add(UiDropdownItem(template.labelKey.lang) {
                    val edit = SceneEdit.Branch(node.address, node.uniqueChildName(template.name), null, template.create())
                    insertBranch(state, node, edit)
                })
            }
        }
        return@buildList
    }

    SceneAssetDrop.pasteCopyItem(node) { insertBranch(state, node, it) }?.let(::add)

    add(
        UiDropdownItem(
            Lang.Hollowengine.Gui.Ide.Objects.ADD_NODE.lang,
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
            Lang.Hollowengine.Gui.RigEditor.ATTACH_EFFECT_PART.lang,
            mark = UiMenuParts.icon(PartIcons.EFFECT),
            children = componentTypeItems(effects) { descriptor ->
                val prefab = VfxBranch.singleNodePrefab(descriptor)
                insertBranch(state, node, prefab.insertion(node, VfxBranch.defaultNodeName(descriptor.type)))
            },
        ),
    )

    if (isRoot && document.prefab.ownerType == PrefabOwner.SCENE) {
        val sceneChoices = sceneComponentChoices(node.scene, syncOnly = false)
        if (sceneChoices.isNotEmpty()) add(UiDropdownItem(
            Lang.Hollowengine.Gui.RigEditor.ATTACH_SCENE.lang,
            mark = UiMenuParts.icon(PartIcons.ADD),
            children = componentTypeItems(sceneChoices) { value ->
                val data = SceneComponentData.initial(value)
                val id = UUID.randomUUID()
                if (document.edit(SceneEdit.Component(SceneAddress.scene(), id, null, data))) {
                    state.revealNode(null)
                    state.selectComponent(SceneAddress.scene(), id)
                }
            },
        ))
        return@buildList
    }
    val choices = sceneComponentChoices(node, syncOnly = false).filterNot {
        UiWidget::class.java.isAssignableFrom(it.type.java) || UiWidgetModifier::class.java.isAssignableFrom(it.type.java)
    }
    if (choices.isNotEmpty() || attachments.isNotEmpty()) {
        add(
            UiDropdownItem(
                Lang.Hollowengine.Gui.RigEditor.ATTACH.lang,
                mark = UiMenuParts.icon(PartIcons.ADD),
                children = attachments + componentTypeItems(choices) { value ->
                    val id = UUID.randomUUID()
                    val data = SceneComponentData.initial(value)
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
        add(activeSession.audio.addMenu(SceneAddress.self(targetPath), activeSession.time))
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
                    Lang.Hollowengine.Gui.Vfx.DUPLICATE.lang,
                    mark = UiMenuParts.icon(VfxIcons.DUPLICATE),
                    tail = UiMenuParts.shortcut(HollowKeys.DUPLICATE.shortcut),
                    separatorBefore = true,
                ) {
                    state.vfxDocument.duplicateNode(address)?.let(state::selectNode)
                },
            )
            add(
                UiDropdownItem(
                    Lang.Hollowengine.Gui.Vfx.RENAME.lang,
                    mark = UiMenuParts.icon(VfxIcons.RENAME),
                    tail = UiMenuParts.shortcut(HollowKeys.RENAME.shortcut),
                ) { focusRename(state, address) },
            )
            add(
                UiDropdownItem(
                    Lang.Hollowengine.Gui.Vfx.MOVE_UP.lang,
                    tail = UiMenuParts.shortcut(HollowKeys.MOVE_UP.shortcut),
                    enabled = authoredIndex > 0,
                    separatorBefore = true,
                ) { state.vfxDocument.shiftNode(address, -1) },
            )
            add(
                UiDropdownItem(
                    Lang.Hollowengine.Gui.Vfx.MOVE_DOWN.lang,
                    tail = UiMenuParts.shortcut(HollowKeys.MOVE_DOWN.shortcut),
                    enabled = authoredIndex in 0 until authoredSiblings.lastIndex,
                ) { state.vfxDocument.shiftNode(address, 1) },
            )
            add(
                UiDropdownItem(
                    Lang.Hollowengine.Gui.Vfx.MOVE_OUT.lang,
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
                    Lang.Hollowengine.Gui.Ide.Objects.REMOVE_NODE.lang,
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

internal fun removeComponent(state: SceneEditorState, owner: ComponentOwner, componentId: UUID): Boolean {
    state.ui.cancel()
    val edit = SceneEdit.Component(owner.ownerAddress, componentId, owner.editComponentData(componentId, false), null)
    if (!state.prefabDocument.edit(edit)) return false
    state.selectNode(if (owner !is SceneObject || owner === state.root) null else owner.address)
    return true
}

internal fun removeNode(state: SceneEditorState, node: SceneObject): Boolean {
    state.ui.cancel()
    val parent = node.parent ?: return false
    if (node.isImported) return false
    val edit = SceneEdit.Branch(parent.address, node.name, node.editBranchData(false), null)
    if (!state.prefabDocument.edit(edit)) return false
    state.selectNode(if (parent === state.root) null else parent.address)
    return true
}

private fun canMoveNode(node: SceneObject, targetParent: SceneObject): Boolean {
    if (node.isRemoved || targetParent.isRemoved || node.scene.isClosed || node.scene !== targetParent.scene) return false
    if (node.isImported || node.parent == null || node.parent === targetParent) return false
    if (generateSequence(targetParent) { it.parent }.any { it === node }) return false
    return targetParent.children.none { it.name == node.name } && ComponentHierarchy.placementProblem(node, targetParent) == null
}

private fun moveNode(state: SceneEditorState, node: SceneObject, targetParent: SceneObject): Boolean {
    if (!canMoveNode(node, targetParent)) return false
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
    if (state.selectedAddress?.isExternal == true) return false
    if (state.branchShortcut(key, modifiers, repeat)) return true
    val selectedAddress = state.selectedAddress ?: return false
    if (selectedAddress.isScene) {
        val id = state.selectedComponent ?: return false
        return !repeat && HollowKeys.DELETE.matches(key, modifiers) && removeComponent(state, state.root.scene, id)
    }
    val node = state.vfxDocument.node(selectedAddress) ?: return false
    val componentId = state.selectedComponent
    if (componentId != null && node.component(componentId)?.isUiComponent() != true) {
        return !repeat && HollowKeys.DELETE.matches(key, modifiers) && removeComponent(state, node, componentId)
    }
    val canEdit = node !== state.root && !node.isImported
    return when {
        !repeat && HollowKeys.DELETE.matches(key, modifiers) && canEdit -> removeNode(state, node)
        HollowKeys.RENAME.matches(key, modifiers) && canEdit -> focusRename(state, selectedAddress).let { true }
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
