package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import ru.hollowhorizon.hollowengine.client.ui.ide.WorldObjectParts
import ru.hollowhorizon.hollowengine.client.ui.ide.componentIcon
import ru.hollowhorizon.hollowengine.client.ui.ide.componentLabel
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxIcons
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentLabels
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiTreeItem
import ru.hollowhorizon.hollowengine.common.models.ModelArmature
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.UiWidget
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.keyString
import java.util.UUID

internal fun visibleTreeComponents(node: SceneObject, isRoot: Boolean): List<Map.Entry<UUID, Any>> {
    val settingsId = if (isRoot) null else VfxBranch.settingsBinding(node)
    val vfxMeshId = if (settingsId == null) null else VfxBranch.renderedMeshBinding(node)
    val inline = node.isUiNode()
    return node.components.entries.filterNot { (id, value) ->
        inline && value.isUiComponent() || value is ModelArmature || id == settingsId || id == vfxMeshId ||
            ComponentRegistry.ofOrNull(value::class)?.codec?.descriptor?.let(ComponentLabels::isHidden) == true
    }
}

internal class SceneTreeRows(
    private val state: SceneEditorState,
    title: String,
    private val expandAll: Boolean = false,
) {
    val nodes = HashMap<String, SceneObject>()
    val components = HashMap<String, Pair<ComponentOwner, UUID>>()
    private val componentNames = HashMap<String, List<String>>()
    val items = buildList<UiTreeItem<Any?>> { appendNode(state.root, title, 0) }

    private fun MutableList<UiTreeItem<Any?>>.appendNode(node: SceneObject, label: String, depth: Int) {
        val root = depth == 0
        val address = node.address
        val key = if (root) SceneRootId else address.keyString()
        val open = expandAll || (if (root) state.rootExpanded else key in state.expanded)
        val visible = visibleTreeComponents(node, root)
        val sceneEntries = if (root) WorldObjectParts.visibleComponents(node.scene) else emptyList()
        val icon = when {
            root && state.isVfxFile -> VfxIcons.EFFECT
            root -> WorldObjectParts.nodeIcon(node)
            else -> node.componentOfType<UiWidget>(true)?.let(::componentIcon)
                ?: VfxBranch.settings(node)?.let(::componentIcon) ?: WorldObjectParts.nodeIcon(node)
        }
        val selected = if (root) {
            !state.selectionCleared && state.selectedAddress == null || state.selectedAddress == address && node.isUiNode()
        } else {
            state.selectedAddress == address &&
                (state.selectedComponent == null || state.selectedComponent?.let(node::component)?.isUiComponent() == true)
        }
        if (!root) nodes[key] = node
        add(UiTreeItem(
            id = key, label = label, depth = depth, payload = node.takeUnless { root }, icon = icon,
            hasChildren = sceneEntries.isNotEmpty() || visible.isNotEmpty() || node.children.isNotEmpty(), expanded = open, selected = selected,
            tags = if (root || state.nodeEnabled(address)) emptyList() else listOf("scene-node-hidden"),
        ))
        if (!open) return

        if (expandAll) {
            val inline = node.isUiNode()
            val emitter = if (root) null else VfxBranch.settingsBinding(node)
            for ((id, value) in node.components) {
                if (id == emitter || inline && value.isUiComponent()) index(key, value)
            }
        }
        for ((id, value) in sceneEntries) {
            val componentKey = "$key/scene/$id"
            components[componentKey] = node.scene to id
            if (expandAll) index(componentKey, value)
            add(UiTreeItem(
                id = componentKey, label = componentLabel(value), depth = depth + 1, payload = null,
                icon = componentIcon(value),
                selected = state.selectedComponent == id && state.selectedAddress?.isScene == true,
            ))
        }
        for ((id, value) in visible) {
            val componentKey = "$key/$id"
            components[componentKey] = node to id
            if (expandAll) index(componentKey, value)
            add(UiTreeItem(
                id = componentKey, label = componentLabel(value), depth = depth + 1, payload = null,
                icon = componentIcon(value),
                selected = state.selectedComponent == id &&
                    (state.selectedAddress == address || root && state.selectedAddress == null),
            ))
        }
        for (child in node.children) appendNode(child, WorldObjectParts.nodeLabel(child), depth + 1)
    }

    private fun index(key: String, value: Any) {
        val type = ComponentRegistry.ofOrNull(value::class)
        val names = listOfNotNull(componentLabel(value), type?.id?.toString(), type?.type?.simpleName)
        componentNames[key] = componentNames[key].orEmpty() + names
    }

    fun search(query: String): List<UiTreeItem<Any?>> {
        val result = ArrayList<UiTreeItem<Any?>>()
        for (row in items.asReversed()) {
            val branch = (result.lastOrNull()?.depth ?: -1) > row.depth
            if (branch || row.label.contains(query, ignoreCase = true) ||
                componentNames[row.id]?.any { it.contains(query, ignoreCase = true) } == true
            ) {
                result += row.copy(expanded = branch, hasChildren = branch)
            }
        }
        result.reverse()
        return result
    }
}
