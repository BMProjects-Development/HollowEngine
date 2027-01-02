package ru.hollowhorizon.hollowengine.client.ui.entity

import androidx.compose.runtime.CompositionLocalProvider
import ru.hollowhorizon.hollowengine.client.ui.inspector.LocalDriverMenu
import ru.hollowhorizon.hollowengine.client.ui.inspector.driverMenu

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.SceneSourceSection
import ru.hollowhorizon.hollowengine.client.ui.ide.WorldObjectParts
import ru.hollowhorizon.hollowengine.client.ui.inspector.DisclosureArrow
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorIconButton
import ru.hollowhorizon.hollowengine.client.ui.inspector.TextRow
import ru.hollowhorizon.hollowengine.client.ui.inspector.Vec3Row
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.ComponentHierarchy
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.PrefabOwner
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.SceneSource
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerDegreesXyz
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import ru.hollowhorizon.hollowengine.generated.Lang

/**
 * Displays and edits the selected entity's live [SceneObject] hierarchy inside [EntitySidebar]:
 * tree navigation, child node creation/removal, `SceneSource` mounting, and child transforms.
 */
@Composable
internal fun EntitySceneTreeSection(session: EntityEditorSession) {
    session.sceneRevision
    var expanded by remember(session.entityId) { mutableStateOf(true) }
    val selected = session.selectedNode

    Column(tags = listOf("ee-card")) {
        Row(
            tags = listOf("ee-card-head"),
            modifier = Modifier.input(hoverable = true, clickable = true).cursor(UiCursorShape.HAND)
                .onClick { expanded = !expanded },
        ) {
            Image(EntityEditorIcons.COMPONENT, tags = listOf("ee-card-icon"))
            Text(EntityEditorLang.sceneTree, tags = listOf("ee-card-title"), modifier = Modifier.grow(1f))
            if (selected == null || ComponentHierarchy.childProblem(selected) == null) {
                InspectorIconButton(EntityEditorIcons.ADD, EntityEditorLang.addNode) {
                    session.addChildNode(selected)
                    expanded = true
                }
            }
            DisclosureArrow(expanded)
        }

        if (!expanded) return@Column

        Column(tags = listOf("ee-tree-list")) {
            Row(id = "ee-scene", tags = if (selected == null) listOf("ee-tree-row", "selected") else listOf("ee-tree-row"),
                modifier = Modifier.input(hoverable = true, clickable = true).cursor(UiCursorShape.HAND)
                    .onClick { session.selectNode(SceneAddress.scene()) }) {
                Text(Lang.Hollowengine.Gui.Prefab.SCENE.lang, tags = listOf("ee-tree-label"))
            }
            for (root in session.roots) SceneNodeRows(session, root, depth = 1)
        }

        if (selected == null) {
            SceneSourceSection(
                id = "entity-${session.entityId}-scene-source",
                title = Lang.Hollowengine.Gui.Ide.Objects.SCENE_SOURCE.lang,
                placeholder = Lang.Hollowengine.Gui.Ide.Objects.SCENE_SOURCE_PLACEHOLDER.lang,
                clearTooltip = Lang.Hollowengine.Gui.Ide.Objects.SCENE_SOURCE_CLEAR.lang,
                current = session.snapshot.sceneSource?.location.orEmpty(),
                baseType = PrefabOwner.SCENE,
            ) { next -> session.setOwnerSource(next?.let(::SceneSource)) }
            return@Column
        }
        if (!selected.isSynthetic) {
            SceneSourceSection(
                id = "entity-${session.entityId}-${selected.address}-source",
                title = Lang.Hollowengine.Gui.Ide.Objects.SCENE_SOURCE.lang,
                placeholder = Lang.Hollowengine.Gui.Ide.Objects.SCENE_SOURCE_PLACEHOLDER.lang,
                clearTooltip = Lang.Hollowengine.Gui.Ide.Objects.SCENE_SOURCE_CLEAR.lang,
                current = selected.sceneSource?.location.orEmpty(),
                owner = selected,
            ) { next ->
                session.setSceneSource(selected, next?.let(::SceneSource))
            }
        }

        if (selected !== session.sceneRoot) {
            SelectedNodeProperties(session, selected)
        }
    }
}

@Composable
private fun SceneNodeRows(session: EntityEditorSession, node: SceneObject, depth: Int) {
    if (node.isRemoved || node.isSynthetic) return
    val visibleChildren = node.children.filter { !it.isRemoved && !it.isSynthetic }
    val isExpanded = node.address in session.expandedNodes
    val isSelected = node === session.selectedNode
    val isRoot = node === session.sceneRoot
    val rowTags = buildList {
        add("ee-tree-row")
        if (isSelected) add("selected")
        if (!node.enabled) add("disabled")
    }

    Row(
        id = "ee-node-${node.address}",
        tags = rowTags,
        modifier = Modifier.input(hoverable = true, clickable = true).cursor(UiCursorShape.HAND)
            .onClick { session.selectNode(node.address) },
    ) {
        if (depth > 0) Box(modifier = Modifier.size((depth * 12).px, 1.px))
        if (visibleChildren.isNotEmpty()) {
            Box(
                id = "ee-node-toggle-${node.address}",
                modifier = Modifier.size(14.px, 14.px).input(hoverable = true, clickable = true)
                    .cursor(UiCursorShape.HAND)
                    .onClick { session.toggleExpanded(node.address) },
            ) {
                DisclosureArrow(isExpanded)
            }
        } else {
            Box(modifier = Modifier.size(14.px, 14.px))
        }
        Image(WorldObjectParts.nodeIcon(node), tags = listOf("ee-tree-icon"))
        Text(
            if (isRoot) EntityEditorLang.rootNode else WorldObjectParts.nodeLabel(node),
            tags = listOf("ee-tree-label"),
            modifier = Modifier.grow(1f),
        )
        if (!isRoot && !node.isImported) {
            InspectorIconButton(
                if (node.enabled) EntityEditorIcons.EYE else EntityEditorIcons.EYE_OFF,
                EntityEditorLang.nodeEnabled,
            ) {
                session.setNodeEnabled(node, !node.enabled)
            }
            InspectorIconButton(EntityEditorIcons.REMOVE, EntityEditorLang.removeNode, tags = listOf("ee-card-remove")) {
                session.removeNode(node)
            }
        }
    }

    if (isExpanded) {
        visibleChildren.forEach { child ->
            key(child.address.toString()) {
                SceneNodeRows(session, child, depth + 1)
            }
        }
    }
}

@Composable
private fun SelectedNodeProperties(session: EntityEditorSession, node: SceneObject) {
    val pose = session.nodePose(node)
    val address = node.address.toString()

    Column(tags = listOf("ee-card-body")) {
        if (!node.isImported && node.parent != null) {
            TextRow(
                label = EntityEditorLang.nodeName,
                value = node.name,
                id = "ee-node-name-$address",
            ) { updated ->
                session.renameNode(node, updated)
            }
        }
        Text(EntityEditorLang.nodeTransform, tags = listOf("insp-hint"))
        CompositionLocalProvider(LocalDriverMenu provides driverMenu(node, null, null, session::openDriver)) {
            Vec3Row(
                label = EntityEditorLang.nodePosition,
                driverPath = "position",
                value = Vec3f(pose.translation),
                path = "/entity/node/$address/pos",
            ) { next ->
                session.setNodePose(node, TrsTransformF().setCompositionOf(next, pose.rotation, pose.scale))
            }
            Vec3Row(
                label = EntityEditorLang.nodeRotation,
                driverPath = "rotation",
                value = pose.rotation.eulerDegreesXyz(),
                path = "/entity/node/$address/rot",
                step = 1.0,
            ) { next ->
                session.setNodePose(
                    node,
                    TrsTransformF().setCompositionOf(pose.translation, eulerRotationXyz(next), pose.scale),
                )
            }
            Vec3Row(
                label = EntityEditorLang.nodeScale,
                driverPath = "scale",
                value = Vec3f(pose.scale),
                path = "/entity/node/$address/scale",
            ) { next ->
                session.setNodePose(node, TrsTransformF().setCompositionOf(pose.translation, pose.rotation, next))
            }
        }
    }
}
