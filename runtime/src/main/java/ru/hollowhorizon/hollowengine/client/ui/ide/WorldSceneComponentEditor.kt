package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.JsonObject
import net.minecraft.client.Minecraft
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.editor.SceneNodeGizmo
import ru.hollowhorizon.hollowengine.client.editor.WorldHistory
import ru.hollowhorizon.hollowengine.client.editor.WorldObjectEditing
import ru.hollowhorizon.hollowengine.client.history.SceneEditStep
import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.models.internal.manager.RigAssets
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.rig.RigEditing
import ru.hollowhorizon.hollowengine.client.ui.ide.files.rig.rigText
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxEditing
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.client.vfx.played
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.attachments.components.Model
import ru.hollowhorizon.hollowengine.common.entities.objects.EditWorldScenePacket
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.models.ModelRig
import ru.hollowhorizon.hollowengine.common.models.RigAttachmentTypes
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.util.*

internal fun componentLabel(value: Any): String {
    val type = ComponentDescriptorRegistry.descriptorOrNull(value::class)
    return type?.let { ComponentLabels.componentName(it.id, it.serializer.descriptor) }
        ?: value::class.simpleName.orEmpty()
}

internal fun componentIcon(value: Any): String {
    val serializer = ComponentDescriptorRegistry.descriptorOrNull(value::class)?.serializer ?: RigAttachmentTypes.of(
        value
    )?.serializer
    return serializer?.descriptor?.let(::componentIcon) ?: PartIcons.ATTACHMENT
}

internal fun sceneComponentChoices(owner: SceneObject, syncOnly: Boolean): List<Any> =
    ComponentDescriptorRegistry.mapNotNull { holder ->
        val type = holder.value
        if (syncOnly && type.syncPolicy != ComponentSyncPolicy.SYNC || ComponentLabels.isHidden(type.serializer.descriptor) || VfxNodeSpec::class.java.isAssignableFrom(
                type.value.java
            )
        ) {
            return@mapNotNull null
        }
        runCatching { type.create() }.getOrNull()?.takeIf(owner::accepts)
    }

internal fun sceneComponentInspector(
    key: String, history: UndoHistory,
    read: () -> Any?, change: (Any) -> Unit,
): InspectorTarget? {
    val value = read() ?: return null
    val descriptor = ComponentDescriptorRegistry.descriptorOrNull(value::class) ?: return null
    val serializer = ComponentJson.serializerOf(value) ?: return null
    return InspectorTarget(key, componentLabel(value), componentIcon(value), history = history) {
        val json = read()?.let(ComponentJson::encode) ?: return@InspectorTarget
        Column(tags = listOf("insp-body")) {
            ComponentLabels.componentDescription(serializer.descriptor)?.let { Hint(it) }
            AutoFields(descriptor.id, serializer.descriptor, json, "/$key") { changed ->
                ComponentJson.decode(serializer, changed)?.let(change)
            }
        }
    }
}

internal fun sceneNodeInspector(
    key: String, node: SceneObject, history: UndoHistory,
    observe: () -> Any? = { null },
    change: (SceneEdit, String?) -> Unit,
): InspectorTarget = InspectorTarget(key, node.name, PartIcons.BONE, history = history) {
    observe()
    if (node.isRemoved) return@InspectorTarget
    Column(tags = listOf("insp-body")) {
        if (node.createdId != null) {
            TextField(node.name, { name ->
                if (name.isNotBlank()) change(SceneEdit.Rename(node.address, node.name, name), null)
            }, id = "$key/name", modifier = Modifier.size(100.percent, 24.px))
        }
        val pose = if (node.modelSource == null) node.localTransform else node.restTransform
        val serializer = SceneTransformSerializer
        val json = ComponentJson.format.encodeToJsonElement(serializer, pose) as JsonObject
        AutoFields("hollowengine:transform".rl, serializer.descriptor, json, "$key/pose") { changed ->
            val transform = runCatching { ComponentJson.format.decodeFromJsonElement(serializer, changed) }.getOrNull()
            val normalized = transform?.copyValidatedPoseTo(TrsTransformF()) ?: return@AutoFields
            change(
                SceneEdit.Pose(node.address, node.editPoseData(), SceneTreeData.writePose(normalized)),
                "$key/pose"
            )
        }
    }
}

internal fun sceneNodeActivityItem(node: SceneObject, change: (SceneEdit.Enable) -> Unit): UiDropdownItem =
    UiDropdownItem(rigText(if (node.enabled) "visible" else "hidden")) {
        change(SceneEdit.Enable(node.address, node.enabled, !node.enabled))
    }

internal object WorldSceneComponentEditor {
    private var editRevision by mutableIntStateOf(0)

    fun addMenu(entity: WorldObjectEntity, root: SceneObject = entity.sceneObject): List<UiDropdownItem> {
        val ownerAddress = if (root === entity.sceneObject) null else root.address
        val nodeMenu =
            UiDropdownItem("${WorldObjectEditing.LANG}.add_node".lang, mark = UiMenuParts.icon(PartIcons.ADD)) {
                var index = 1
                var name = "node_$index"
                while (root.children.any { it.name == name }) name = "node_${++index}"
                val id = UUID.randomUUID()
                if (editNode(entity, root, id, CompoundTag().apply {
                        putString("name", name)
                        putBoolean("enabled", true)
                    })) {
                    WorldObjectScene.expand(entity.uuid.toString())
                    ownerAddress?.let {
                        WorldObjectScene.expand(
                            WorldObjectParts.rowId(
                                entity.uuid, PartPath(sceneAddress = it)
                            )
                        )
                    }
                    WorldObjectParts.select(
                        PartRef(entity.id, entity.uuid, PartPath(sceneAddress = SceneAddress(id))),
                        WorldObjectParts.of(entity)
                    )
                }
            }
        val effectMenu = UiDropdownItem(
            rigText("attach_effect_part"),
            mark = UiMenuParts.icon(PartIcons.EFFECT),
            children = VfxNodeTypes.all.mapNotNull { type ->
                val create = type.createDefault ?: return@mapNotNull null
                UiDropdownItem(type.titleKey.lang, mark = UiMenuParts.icon(type.icon)) {
                    val prefab = VfxBranch.import(VfxEffect(nodes = listOf(create())))
                    insertBranch(entity, root, prefab.insertion(root, "effect"))
                }
            },
        )
        val types = sceneComponentChoices(root, syncOnly = true)
        if (types.isEmpty()) return listOf(nodeMenu, effectMenu)
        return listOf(
            nodeMenu, effectMenu, UiDropdownItem(
                rigText("attach"),
                mark = UiMenuParts.icon(PartIcons.ADD),
                children = types.map { value ->
                    UiDropdownItem(componentLabel(value), mark = UiMenuParts.icon(componentIcon(value))) {
                        val id = UUID.randomUUID()
                        val data =
                            SceneComponentData.encode(value, enabled = true, syncOnly = true) ?: return@UiDropdownItem
                        if (edit(entity, root, id, data)) {
                            WorldObjectScene.expand(entity.uuid.toString())
                            ownerAddress?.let {
                                WorldObjectScene.expand(
                                    WorldObjectParts.rowId(
                                        entity.uuid, PartPath(sceneAddress = it)
                                    )
                                )
                            }
                            val ref =
                                PartRef(entity.id, entity.uuid, PartPath(componentId = id, sceneAddress = ownerAddress))
                            WorldObjectParts.select(ref, WorldObjectParts.of(entity))
                        }
                    }
                },
            )
        )
    }

    fun placeAsset(file: HollowIdeFileDrag, entity: WorldObjectEntity, target: PartPath?): Boolean {
        val owner = if (target == null) entity.sceneObject else owner(entity, target) ?: return false
        val insertion = SceneAssetDrop.insertion(file, owner) ?: return false
        return insertBranch(entity, owner, insertion)
    }

    private fun insertBranch(entity: WorldObjectEntity, owner: SceneObject, edit: SceneEdit.Branch): Boolean {
        if (!apply(entity, edit)) return false
        WorldObjectScene.expand(entity.uuid.toString())
        if (owner !== entity.sceneObject) {
            WorldObjectScene.expand(WorldObjectParts.rowId(entity.uuid, PartPath(sceneAddress = owner.address)))
        }
        WorldObjectParts.select(
            PartRef(entity.id, entity.uuid, PartPath(sceneAddress = SceneAddress(edit.id))),
            WorldObjectParts.of(entity),
        )
        return true
    }

    fun target(ref: PartRef): InspectorTarget? {
        val entity = entity(ref) ?: return null
        val owner = owner(entity, ref.path) ?: return null
        val id = ref.path.componentId ?: return null
        return sceneComponentInspector(
            "scene-component-$id", WorldHistory.history,
            read = {
                editRevision
                val snapshot = WorldObjectScene.partsOf(ref.uuid)
                owner.takeUnless { it.isRemoved }?.component(id) ?: snapshot?.component(ref.path)
            },
        ) {
            rewrite(entity, owner, id, it, "component")
        }
    }

    fun remove(ref: PartRef): Boolean {
        val entity = entity(ref) ?: return false
        val owner = owner(entity, ref.path) ?: return false
        return edit(entity, owner, ref.path.componentId ?: return false, null)
    }

    fun nodeTarget(ref: PartRef): InspectorTarget? {
        val entity = entity(ref) ?: return null
        val node = owner(entity, ref.path) ?: return null
        return sceneNodeInspector(
            "scene-node-${node.address}",
            node,
            WorldHistory.history,
            observe = {
                editRevision
                WorldObjectScene.partsOf(ref.uuid)
            },
        ) { edit, mergeKey ->
            apply(entity, edit, mergeKey)
        }
    }

    fun nodeMenu(ref: PartRef): List<UiDropdownItem> {
        val entity = entity(ref) ?: return emptyList()
        val node = owner(entity, ref.path) ?: return emptyList()
        val items = addMenu(entity, node) + sceneNodeActivityItem(node) { apply(entity, it) }
        if (node.createdId == null || node.isModelMount) return items
        return items + UiDropdownItem(
            "${WorldObjectEditing.LANG}.remove_node".lang, mark = UiMenuParts.icon(PartIcons.REMOVE)
        ) {
            if (removeNode(ref)) WorldObjectParts.clear()
        }
    }

    fun removeNode(ref: PartRef): Boolean {
        val entity = entity(ref) ?: return false
        val node = owner(entity, ref.path) ?: return false
        return editNode(entity, node.parent ?: return false, node.createdId ?: return false, null)
    }

    fun canMove(ref: PartRef, destination: PartRef?): Boolean = moveNodes(ref, destination) != null

    fun move(ref: PartRef, destination: PartRef?): Boolean {
        val (entity, node, parent) = moveNodes(ref, destination) ?: return false
        return apply(entity, SceneEdit.Move(node.address, node.parent?.address ?: return false, parent.address))
    }

    private fun moveNodes(ref: PartRef, destination: PartRef?): Triple<WorldObjectEntity, SceneObject, SceneObject>? {
        if (ref.path.componentId != null || ref.path.sceneAddress == null) return null
        val entity = entity(ref) ?: return null
        if (destination != null && (destination.uuid != ref.uuid || destination.path.componentId != null || destination.path.sceneAddress == null)) return null
        val node = owner(entity, ref.path) ?: return null
        if (node.createdId == null || node.isModelMount) return null
        val parent = if (destination == null) entity.sceneObject else owner(entity, destination.path) ?: return null
        if (generateSequence(parent) { it.parent }.any { it === node } || parent.children.any { !it.isModelMount && it.name == node.name }) return null
        return Triple(entity, node, parent)
    }

    fun nodeGizmo(ref: PartRef): SceneNodeGizmo? {
        val entity = entity(ref) ?: return null
        val node = owner(entity, ref.path) ?: return null
        return SceneNodeGizmo(entity, node, { transform ->
            if (!node.isRemoved) {
                val normalized = transform.copyValidatedPoseTo(TrsTransformF()) ?: return@SceneNodeGizmo
                apply(
                    entity,
                    SceneEdit.Pose(node.address, node.editPoseData(), SceneTreeData.writePose(normalized)),
                    "pose:${node.address}"
                )
            }
        }, ref.path.encode())
    }

    fun effectEditing(ref: PartRef): VfxEditing? {
        val entity = entity(ref) ?: return null
        val owner = owner(entity, ref.path) ?: return null
        val id = ref.path.componentId ?: return null
        fun spec() = owner.component(id) as? VfxComponent
        spec() ?: return null
        return object : VfxEditing {
            override val history get() = WorldHistory.history
            override val effect: VfxEffect get() = spec()?.played() ?: VfxEffect.EMPTY
            override fun beginGesture() = history.begin()
            override fun endGesture() = history.commit()
            override fun edit(
                mergeKey: String?,
                recorded: Boolean,
                label: UndoLabel?,
                change: (VfxEffect) -> VfxEffect,
            ) {
                val current = spec() ?: return
                rewrite(entity, owner, id, current.copy(ownEffect = change(effect)), mergeKey, label, recorded)
            }
        }
    }

    fun rigEditing(entity: WorldObjectEntity, binding: SceneModelRef): RigEditing? {
        val owner = binding.owner
        val id = binding.binding ?: return null
        fun model() = owner.component(id) as? Model
        return object : RigEditing {
            override val history get() = WorldHistory.history
            override val rig get() = model()?.rig ?: ModelRig.EMPTY
            override val occupied get() = RigAssets.of(ResourceLocation.tryParse(model()?.model.orEmpty())).overlay(rig)
            override fun beginGesture() = history.begin()
            override fun endGesture() = history.commit()
            override fun edit(mergeKey: String?, label: UndoLabel?, change: (ModelRig) -> ModelRig) {
                val current = model() ?: return
                rewrite(entity, owner, id, current.copy(rig = change(current.rig)), mergeKey, label)
            }
        }
    }

    private fun rewrite(
        entity: WorldObjectEntity, owner: SceneObject, id: UUID, value: Any, mergeKey: String?,
        label: UndoLabel? = null, recorded: Boolean = true,
    ) {
        val next = SceneComponentData.encode(value, owner.componentEnabled(id), syncOnly = true) ?: return
        edit(entity, owner, id, next, mergeKey, label, recorded)
    }

    private fun edit(
        entity: WorldObjectEntity, owner: SceneObject, id: UUID, next: CompoundTag?, mergeKey: String? = null,
        label: UndoLabel? = null, recorded: Boolean = true,
    ): Boolean {
        if (owner.isRemoved) return false
        val edit = SceneEdit.Component(owner.address, id, owner.editComponentData(id, syncOnly = true), next)
        return apply(entity, edit, mergeKey?.let { "$id/$it" }, label, recorded)
    }

    private fun editNode(entity: WorldObjectEntity, parent: SceneObject, id: UUID, next: CompoundTag?): Boolean {
        if (parent.isRemoved) return false
        val before = parent.scene.resolve(SceneAddress(id))?.editBranchData(syncOnly = true)
        return apply(entity, SceneEdit.Branch(parent.address, id, before, next))
    }

    private fun apply(
        entity: WorldObjectEntity, edit: SceneEdit, mergeKey: String? = null,
        label: UndoLabel? = null, recorded: Boolean = true,
    ): Boolean {
        val operation = if (edit is SceneEdit.Branch) UUID.randomUUID() else null
        fun write(change: SceneEdit, restore: Boolean = false): Boolean {
            if (entity.isRemoved) return false
            val root = entity.sceneObject
            if (!runCatching { change.applyTo(root, syncOnly = true) }.getOrDefault(false)) return false
            entity.onComponentsChanged()
            editRevision++
            val sequence = AttachmentRegistry.attachments(entity).nextSceneEditSequence()
            EditWorldScenePacket(entity.id, entity.uuid, change, operation, restore, sequence).send()
            return true
        }

        if (edit == edit.inverse() || !write(edit)) return false
        if (recorded) {
            val root = entity.sceneObject
            val applied = edit.withResult(root, syncOnly = true)
            WorldHistory.record(entity.id, SceneEditStep(root, label ?: UndoLabel.EDIT, applied) {
                write(it, restore = it is SceneEdit.Branch && it.after != null)
            }, mergeKey)
        }
        return true
    }

    private fun owner(entity: WorldObjectEntity, path: PartPath): SceneObject? {
        val root = entity.sceneObjectOrNull ?: return null
        return path.sceneAddress?.let { root.resolveEditTarget(it) } ?: root.takeIf { path.sceneAddress == null }
    }

    private fun entity(ref: PartRef): WorldObjectEntity? =
        (Minecraft.getInstance().level?.getEntity(ref.entityId) as? WorldObjectEntity)?.takeIf { it.uuid == ref.uuid }
}
