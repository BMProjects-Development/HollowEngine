package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.*
import net.minecraft.client.Minecraft
import ru.hollowhorizon.hollowengine.client.editor.PartGizmo
import ru.hollowhorizon.hollowengine.client.editor.WorldHistory
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorSelection
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorTarget
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiTreeItem
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.colliders.resolveNodeWorldTransform
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import java.util.*

/**
 * Parts of world objects in the scene window: nodes, components, models, and effects of each [ru.hollowhorizon.hollowengine.common.scene.SceneObject].
 */
@ClientOnly
internal object WorldObjectParts {
    private const val SOURCE = "world-object-parts"
    private const val ROW = '\u001D'

    var selected by mutableStateOf<PartRef?>(null)
        private set

    fun of(entity: WorldObjectEntity): ObjectParts = PartsReader().read(entity.sceneObjectOrNull) { owner ->
        ClientModelMount.ofRoot(owner)?.takeIf { it.isMounted }
    }

    fun rootMenu(entity: WorldObjectEntity): List<UiDropdownItem> = WorldSceneComponentEditor.addMenu(entity)

    fun rowId(uuid: UUID, path: PartPath) = "$uuid$ROW${path.encode()}"

    /** The object and part a row stands for; null for any other row. */
    fun parse(id: String): Pair<UUID, PartPath>? {
        val separator = id.indexOf(ROW).takeIf { it > 0 } ?: return null
        val uuid = runCatching { UUID.fromString(id.substring(0, separator)) }.getOrNull() ?: return null
        return uuid to (PartPath.decode(id.substring(separator + 1)) ?: return null)
    }

    /** The rows of an object's parts under the object's own row, at [depth]. */
    fun appendRows(
        items: MutableList<UiTreeItem<Any?>>,
        uuid: UUID,
        entityId: Int,
        parts: ObjectParts,
        depth: Int,
        open: (String) -> Boolean,
    ) {
        val selectedPath = selected?.takeIf { it.uuid == uuid }?.path
        fun add(node: PartNode, level: Int) {
            val id = rowId(uuid, node.path)
            items += UiTreeItem(
                id = id,
                label = node.label,
                depth = level,
                payload = entityId,
                icon = node.icon,
                hasChildren = node.children.isNotEmpty(),
                expanded = open(id),
                selected = node.path == selectedPath,
            )
            if (open(id)) node.children.forEach { add(it, level + 1) }
        }
        parts.roots.forEach { add(it, depth) }
    }

    fun select(ref: PartRef, parts: ObjectParts) {
        val target = when {
            ref.path.componentId != null -> WorldSceneComponentEditor.target(ref) ?: return
            ref.path.sceneAddress != null -> WorldSceneComponentEditor.nodeTarget(ref) ?: return
            else -> return
        }
        selected = ref
        InspectorSelection.publish(SOURCE, target)
    }

    fun clear() {
        selected = null
        InspectorSelection.release(SOURCE)
    }

    fun menu(ref: PartRef, parts: ObjectParts): List<UiDropdownItem> {
        parts.find(ref.path) ?: return emptyList()
        if (ref.path.componentId != null) {
            return listOf(
                UiDropdownItem(
                    "hollowengine.gui.rig_editor.remove_attachment".lang,
                    mark = UiMenuParts.icon(PartIcons.REMOVE),
                ) {
                    if (WorldSceneComponentEditor.remove(ref) && selected == ref) clear()
                },
            )
        }
        if (ref.path.sceneAddress != null) return WorldSceneComponentEditor.nodeMenu(ref)
        return emptyList()
    }

    fun handleKey(key: Int, modifiers: Int, parts: (UUID) -> ObjectParts?): Boolean {
        val ref = selected ?: return false
        parts(ref.uuid) ?: return false
        if (ref.path.componentId != null) {
            if (!HollowKeys.DELETE.matches(key, modifiers) || !WorldSceneComponentEditor.remove(ref)) return false
            clear()
            return true
        }
        if (ref.path.sceneAddress != null) {
            if (!HollowKeys.DELETE.matches(key, modifiers) || !WorldSceneComponentEditor.removeNode(ref)) return false
            clear()
            return true
        }
        return false
    }

    fun selectedPart(): PartGizmo? {
        val ref = selected?.takeIf { it.path.componentId == null } ?: return null
        if (ref.path.sceneAddress == null) return null
        return WorldSceneComponentEditor.nodeGizmo(ref)
    }

    fun selectedDecal(partialTick: Float): Pair<Decal, Mat4f>? {
        val ref = selected ?: return null
        val path = ref.path
        if (path.componentId == null && path.sceneAddress == null) return null
        val entity =
            (Minecraft.getInstance().level?.getEntity(ref.entityId) as? WorldObjectEntity)?.takeIf { it.uuid == ref.uuid }
                ?: return null
        val root = entity.sceneObjectOrNull ?: return null
        val owner = if (path.sceneAddress == null) root else root.scene.resolve(path.sceneAddress) ?: return null
        val decal = if (path.componentId != null) owner.component(path.componentId) as? Decal
        else owner.components.values.firstOrNull { it is Decal } as? Decal
        decal ?: return null
        val world = resolveNodeWorldTransform(entity, partialTick).matrixF.mul(owner.worldTransform, MutableMat4f())
        return decal to world
    }
}
