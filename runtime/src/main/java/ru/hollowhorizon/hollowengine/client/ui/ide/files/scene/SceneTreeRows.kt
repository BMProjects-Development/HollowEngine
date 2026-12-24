package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import ru.hollowhorizon.hollowengine.client.ui.ide.WorldObjectParts
import ru.hollowhorizon.hollowengine.client.ui.ide.componentIcon
import ru.hollowhorizon.hollowengine.client.ui.ide.componentLabel
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.storageKey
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
        inline && value.isUiComponent() || value.hasComponentType<ModelArmature>() || id == settingsId || id == vfxMeshId ||
            ComponentRegistry.typeOf(value)?.codec?.descriptor?.let(ComponentLabels::isHidden) == true
    }
}

internal fun SceneAddress.participantRowId() = "participant/${storageKey()}"

internal class SceneTreeRows(
    private val state: SceneEditorState,
    title: String,
    private val expandAll: Boolean = false,
) {
    val nodes = HashMap<String, SceneObject>()
    val components = HashMap<String, Pair<ComponentOwner, UUID>>()
    private val componentNames = HashMap<String, List<String>>()
    val participants = mutableMapOf<String, Pair<SceneAddress, UUID?>>()
    val items = buildList<UiTreeItem<Any?>> {
        appendNode(state.root, title, 0)
        val group = state.animations.embedded?.participantGroup ?: return@buildList
        val actors = state.animations.participants.actors
        val open = expandAll || ParticipantsId !in state.expanded
        add(UiTreeItem(id = ParticipantsId, label = group, depth = 0, payload = null,
            hasChildren = actors.isNotEmpty(), expanded = open))
        if (!open || actors.isEmpty()) return@buildList
        val entries = state.animations.session?.componentEntries().orEmpty().filter { it.key.owner != null }.groupBy { it.key.target }
        fun appendActor(address: SceneAddress, node: SceneObject, name: String, depth: Int) {
            val id = address.participantRowId()
            participants[id] = address to null
            val expanded = expandAll || id in state.expanded
            val selected = state.selectedAddress == address
            val parts = entries[address].orEmpty()
            add(UiTreeItem(id = id, label = name, depth = depth, payload = null, icon = WorldObjectParts.nodeIcon(node),
                selected = selected && state.selectedComponent == null, expanded = expanded,
                hasChildren = address.isScene || node.children.isNotEmpty() || parts.isNotEmpty()))
            if (!expanded) return
            for (entry in parts) {
                val partId = "$id/${entry.key.id}"
                participants[partId] = address to entry.key.id
                add(UiTreeItem(id = partId, label = componentLabel(entry.spec), depth = depth + 1, payload = null,
                    selected = selected && state.selectedComponent == entry.key.id, icon = componentIcon(entry.spec)))
            }
            if (address.isScene) appendActor(address.copy(isScene = false), node, node.name, depth + 1)
            else for (child in node.children) appendActor(address.child(child.name), child, WorldObjectParts.nodeLabel(child), depth + 1)
        }
        for ((id, actor) in actors) appendActor(SceneAddress.scene(id), actor.rest, actor.label, 1)
    }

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
            else -> node.config<UiWidget>(true)?.let(::componentIcon)
                ?: VfxBranch.settingsBinding(node)?.let(node::component)?.let(::componentIcon) ?: WorldObjectParts.nodeIcon(node)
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
                selected = state.selectedComponent == id && state.selectedAddress == SceneAddress.scene(),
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
        val type = ComponentRegistry.typeOf(value)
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
