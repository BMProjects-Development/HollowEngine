package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.*
import net.minecraft.client.Minecraft
import ru.hollowhorizon.hollowengine.client.editor.PartGizmo
import ru.hollowhorizon.hollowengine.client.editor.WorldHistory
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.Hint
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
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeTypes
import java.util.*

/**
 * Parts of world objects in the scene window: nodes, components, models, and effects of each [SceneObject].
 */
@ClientOnly
internal object WorldObjectParts {
    private const val SOURCE = "world-object-parts"
    private const val ROW = '\u001D'

    var selected by mutableStateOf<PartRef?>(null)
        private set

    /** Which sections of an effect node are open, shared by every effect in the scene. */
    private val effectInspector by lazy { VfxInspectorState() }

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
            ref.path.componentId != null -> {
                if (ref.path.effectNode != null) effectTarget(ref, WorldSceneComponentEditor.effectEditing(ref) ?: return)
                else WorldSceneComponentEditor.target(ref) ?: return
            }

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
            val effect = WorldSceneComponentEditor.effectEditing(ref)
            val effectMenu = effect?.let { vfxNodeMenu(it, EffectNodes(ref), ref.path.effectNode) }.orEmpty()
            return if (ref.path.effectNode != null) effectMenu else {
                effectMenu + UiDropdownItem(
                    "hollowengine.gui.rig_editor.remove_attachment".lang,
                    mark = UiMenuParts.icon(PartIcons.REMOVE),
                ) {
                    if (WorldSceneComponentEditor.remove(ref) && selected == ref) clear()
                }
            }
        }
        if (ref.path.sceneAddress != null) return WorldSceneComponentEditor.nodeMenu(ref)
        return emptyList()
    }

    fun handleKey(key: Int, modifiers: Int, parts: (UUID) -> ObjectParts?): Boolean {
        val ref = selected ?: return false
        parts(ref.uuid) ?: return false
        if (ref.path.componentId != null) {
            if (ref.path.effectNode == null) {
                if (!HollowKeys.DELETE.matches(key, modifiers) || !WorldSceneComponentEditor.remove(ref)) return false
                clear()
                return true
            }
            val effect = WorldSceneComponentEditor.effectEditing(ref) ?: return false
            return handleVfxNodeKey(effect, EffectNodes(ref), key, modifiers, repeat = false)
        }
        if (ref.path.sceneAddress != null) {
            if (!HollowKeys.DELETE.matches(key, modifiers) || !WorldSceneComponentEditor.removeNode(ref)) return false
            clear()
            return true
        }
        return false
    }

    fun selectedPart(): PartGizmo? {
        val ref = selected?.takeIf { it.path.effectNode == null && it.path.componentId == null } ?: return null
        if (ref.path.sceneAddress == null) return null
        return WorldSceneComponentEditor.nodeGizmo(ref)
    }

    fun selectedDecal(partialTick: Float): Pair<Decal, Mat4f>? {
        val ref = selected?.takeIf { it.path.effectNode == null } ?: return null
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

    private fun effectTarget(ref: PartRef, effect: VfxEditing): InspectorTarget {
        val nodeId = ref.path.effectNode.orEmpty()
        val node = effect.effect.node(nodeId)
        val type = node?.let(VfxNodeTypes::of)
        return InspectorTarget(
            id = "object-part-${ref.entityId}-${ref.path.encode()}",
            title = node?.name ?: nodeId,
            icon = type?.icon,
            subtitle = type?.titleKey?.lang,
        ) {
            val live = effect.effect.node(nodeId) ?: return@InspectorTarget Hint("hollowengine.gui.rig_editor.effect_node_gone".lang)
            key(ref.path) { VfxNodeFields(effect, effectInspector, live) }
        }
    }

    /** The tree of the effect under [ref]'s component, as the scene shows it: a node is selected by its row. */
    private class EffectNodes(private val ref: PartRef) : VfxNodeSelection {
        private val attachment = ref.path.copy(effectNode = null)

        override val selected: String?
            get() = WorldObjectParts.selected?.takeIf {
                it.uuid == ref.uuid && it.path.copy(effectNode = null) == attachment
            }?.path?.effectNode

        override fun select(id: String?) {
            val parts = WorldObjectScene.partsOf(ref.uuid) ?: return
            select(ref.copy(path = attachment.copy(effectNode = id)), parts)
        }

        override fun reveal(parent: String?) =
            WorldObjectScene.expand(rowId(ref.uuid, attachment.copy(effectNode = parent)))
    }
}
