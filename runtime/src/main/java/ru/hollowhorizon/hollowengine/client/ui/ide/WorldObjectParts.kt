package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.Json
import ru.hollowhorizon.hollowengine.client.editor.PartGizmo
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentLabels
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorSelection
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiTreeItem
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.ComponentRegistry
import ru.hollowhorizon.hollowengine.common.scene.ComponentOwner
import ru.hollowhorizon.hollowengine.common.scene.ownerAddress
import ru.hollowhorizon.hollowengine.common.scene.resolveOwner
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneOrNull
import ru.hollowhorizon.hollowengine.common.colliders.resolveNodeWorldTransform
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.hasComponentType
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import java.util.*

internal object PartIcons {
    const val MODEL = "hollowengine:textures/gui/icons/files/model.svg"
    const val BONE = "hollowengine:textures/gui/icons/rig/node.svg"
    const val NODE = "hollowengine:textures/gui/icons/rig/node.svg"
    const val MESH = "hollowengine:textures/gui/icons/box.svg"
    const val EFFECT = "hollowengine:textures/gui/icons/files/effect.svg"
    const val ATTACHMENT = "hollowengine:textures/gui/icons/link.svg"
    const val ADD = "hollowengine:textures/gui/icons/add.svg"
    const val REMOVE = "hollowengine:textures/gui/icons/remove.svg"
    const val VISIBLE = "hollowengine:textures/gui/icons/visible.svg"
    const val INVISIBLE = "hollowengine:textures/gui/icons/invisible.svg"
}

/** Identifies a selected [SceneObject] node or attached component inside a world object scene. */
internal data class WorldSceneSelection(
    val entityId: Int,
    val uuid: UUID,
    val address: SceneAddress,
    val componentId: UUID? = null,
) {
    val isComponent: Boolean get() = componentId != null
    val isNode: Boolean get() = componentId == null
}

/**
 * Direct helpers over [SceneObject] + [SceneAddress] for the world scene tree, without intermediate shadow trees.
 */
@ClientOnly
internal object WorldObjectParts {
    private const val SOURCE = "world-object-parts"
    private const val ROW = '\u001D'
    private const val PART_SEPARATOR = '\u001F'

    var selected by mutableStateOf<WorldSceneSelection?>(null)
        private set

    fun encodePartKey(address: SceneAddress, componentId: UUID? = null): String = buildString {
        append(Json.encodeToString(SceneAddress.serializer(), address))
        componentId?.let { append(PART_SEPARATOR).append(it) }
    }

    fun decodePartKey(text: String): Pair<SceneAddress, UUID?>? {
        val sep = text.indexOf(PART_SEPARATOR)
        val addrText = if (sep >= 0) text.substring(0, sep) else text
        val address =
            runCatching { Json.decodeFromString(SceneAddress.serializer(), addrText) }.getOrNull() ?: return null
        val componentId = if (sep >= 0) {
            runCatching { UUID.fromString(text.substring(sep + 1)) }.getOrNull() ?: return null
        } else {
            null
        }
        return address to componentId
    }

    fun rowId(uuid: UUID, address: SceneAddress, componentId: UUID? = null): String =
        "$uuid$ROW${encodePartKey(address, componentId)}"

    /** The object, scene node address, and optional component ID a tree row stands for; null for other rows. */
    fun parse(id: String): Triple<UUID, SceneAddress, UUID?>? {
        val separator = id.indexOf(ROW).takeIf { it > 0 } ?: return null
        val uuid = runCatching { UUID.fromString(id.substring(0, separator)) }.getOrNull() ?: return null
        val (address, componentId) = decodePartKey(id.substring(separator + 1)) ?: return null
        return Triple(uuid, address, componentId)
    }

    fun visibleComponents(node: ComponentOwner): List<Map.Entry<UUID, Any>> =
        node.components.entries.filterNot { (_, value) ->
            value.hasComponentType<ModelArmature>() || ComponentRegistry.typeOf(value)?.codec?.descriptor?.let(
                ComponentLabels::isHidden
            ) == true
        }

    fun hasVisibleParts(node: SceneObject): Boolean = visibleComponents(node).isNotEmpty() || node.children.isNotEmpty() ||
        node.parent == null && visibleComponents(node.scene).isNotEmpty()

    fun isModelLoading(
        node: SceneObject,
        resolveModelMount: (owner: SceneObject) -> ClientModelMount? = { owner ->
            ClientModelMount.ofRoot(owner)?.takeIf { it.isMounted }
        },
    ): Boolean {
        if (node.hasModelArmature()) {
            val mount = resolveModelMount(node)
            if (mount == null || (mount.location != null && node.children.none { it.modelSource != null })) {
                return true
            }
        }
        return node.children.any { isModelLoading(it, resolveModelMount) }
    }

    fun nodeLabel(node: SceneObject): String = if (node.modelSource != null) node.poseName else node.name

    fun nodeIcon(node: SceneObject): String {
        if (node.modelSource != null) {
            val definition = node.modelSource as? NodeDefinition
            val hasMesh = definition?.mesh != null || node.components.values.any { it.hasComponentType<Mesh>() }
            return when {
                !node.enabled -> PartIcons.INVISIBLE
                hasMesh -> PartIcons.MESH
                else -> PartIcons.BONE
            }
        }
        return if (node.components.values.any { it.hasComponentType<ModelArmature>() }) PartIcons.MODEL else PartIcons.NODE
    }

    /** Appends the visible components and child nodes of [node] at [depth] directly from live [SceneObject]s. */
    fun appendRows(
        items: MutableList<UiTreeItem<Any?>>,
        uuid: UUID,
        entityId: Int,
        node: ComponentOwner,
        depth: Int,
        open: (String) -> Boolean,
        activeSelection: WorldSceneSelection? = selected,
        includeScene: Boolean = true,
    ) {
        val nodeSelected = activeSelection?.takeIf { it.uuid == uuid }
        val owners = if (node is SceneObject && node.parent == null && includeScene) listOf(node.scene, node) else listOf(node)
        for (owner in owners) for ((componentId, value) in visibleComponents(owner)) {
            val nodeAddress = owner.ownerAddress
            val rowId = rowId(uuid, nodeAddress, componentId)
            items += UiTreeItem(
                id = rowId,
                label = componentLabel(value),
                depth = depth,
                payload = entityId,
                icon = componentIcon(value),
                hasChildren = false,
                expanded = false,
                selected = nodeSelected != null && nodeSelected.componentId == componentId && nodeSelected.address == nodeAddress,
            )
        }
        val children = if (node is SceneObject) node.children else node.scene.children
        for (child in children) {
            val childAddress = child.address
            val rowId = rowId(uuid, childAddress)
            val expanded = open(rowId)
            items += UiTreeItem(
                id = rowId,
                label = nodeLabel(child),
                depth = depth,
                payload = entityId,
                icon = nodeIcon(child),
                hasChildren = hasVisibleParts(child),
                expanded = expanded,
                selected = nodeSelected != null && nodeSelected.componentId == null && nodeSelected.address == childAddress,
            )
            if (expanded) appendRows(items, uuid, entityId, child, depth + 1, open, activeSelection, includeScene = false)
        }
    }

    fun select(selection: WorldSceneSelection) {
        val target = when {
            selection.isComponent -> WorldSceneComponentEditor.target(selection) ?: return
            else -> WorldSceneComponentEditor.nodeTarget(selection) ?: return
        }
        selected = selection
        InspectorSelection.publish(SOURCE, target)
    }

    fun clear() {
        selected = null
        InspectorSelection.release(SOURCE)
    }

    fun menu(selection: WorldSceneSelection): List<UiDropdownItem> {
        val entity = WorldSceneComponentEditor.entity(selection) ?: return emptyList()
        val owner = entity.sceneOrNull?.resolveOwner(selection.address) ?: return emptyList()
        val componentId = selection.componentId
        if (componentId != null) {
            if (owner.component(componentId) == null) return emptyList()
            return listOf(
                UiDropdownItem(
                    "hollowengine.gui.rig_editor.remove_attachment".lang,
                    mark = UiMenuParts.icon(PartIcons.REMOVE),
                ) {
                    if (WorldSceneComponentEditor.remove(selection) && selected == selection) clear()
                },
            )
        }
        return WorldSceneComponentEditor.nodeMenu(selection)
    }

    fun handleKey(key: Int, modifiers: Int): Boolean {
        val selection = selected ?: return false
        if (!HollowKeys.DELETE.matches(key, modifiers)) return false
        val removed = if (selection.isComponent) {
            WorldSceneComponentEditor.remove(selection)
        } else {
            WorldSceneComponentEditor.removeNode(selection)
        }
        if (!removed) return false
        clear()
        return true
    }

    fun selectedPart(): PartGizmo? = selected?.takeIf { it.isNode }?.let(WorldSceneComponentEditor::nodeGizmo)

    fun selectedDecal(partialTick: Float): Pair<Decal, Mat4f>? {
        val selection = selected ?: return null
        val entity = WorldSceneComponentEditor.entity(selection) ?: return null
        val owner = WorldSceneComponentEditor.owner(entity, selection.address) ?: return null
        val decal = selection.componentId?.let { owner.component(it) as? Decal }
            ?: if (selection.isNode) owner.components.values.firstOrNull { it is Decal } as? Decal else null
        decal ?: return null
        val world = resolveNodeWorldTransform(entity, partialTick).matrixF.mul(owner.worldTransform, MutableMat4f())
        return decal to world
    }
}
