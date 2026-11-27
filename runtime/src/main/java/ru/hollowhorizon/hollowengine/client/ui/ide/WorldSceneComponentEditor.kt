package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.*
import com.mojang.blaze3d.systems.RenderSystem
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.JsonObject
import net.minecraft.client.Minecraft
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.client.editor.SceneNodeGizmo
import ru.hollowhorizon.hollowengine.client.editor.WorldHistory
import ru.hollowhorizon.hollowengine.client.editor.WorldObjectEditing
import ru.hollowhorizon.hollowengine.client.history.SceneEditStep
import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxIcons
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxInspectorState
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxNodeEditing
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxNodeSpecFields
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.collectVfxBeamTargets
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.entities.objects.EditWorldScenePacket
import ru.hollowhorizon.hollowengine.common.entities.objects.ExtractWorldSceneBranchPacket
import ru.hollowhorizon.hollowengine.common.entities.objects.SceneBranchTransfer
import ru.hollowhorizon.hollowengine.common.entities.objects.TransferWorldSceneBranchPacket
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmitterSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeSpec
import java.util.*

internal fun componentLabel(value: Any): String {
    val type = ComponentDescriptorRegistry.descriptorOrNull(value::class)
    return type?.let { ComponentLabels.componentName(it.id, it.serializer.descriptor) }
        ?: value::class.simpleName.orEmpty()
}

internal fun componentIcon(value: Any): String {
    val serializer = ComponentDescriptorRegistry.descriptorOrNull(value::class)?.serializer
    return serializer?.descriptor?.let(::componentIcon) ?: PartIcons.ATTACHMENT
}

internal fun sceneComponentChoices(owner: SceneObject, syncOnly: Boolean): List<Any> =
    ComponentDescriptorRegistry.mapNotNull { holder ->
        val type = holder.value
        if (syncOnly && type.syncPolicy != ComponentSyncPolicy.SYNC ||
            ComponentLabels.isHidden(type.serializer.descriptor) ||
            VfxNodeSpec::class.java.isAssignableFrom(type.value.java) ||
            !owner.canOfferInEditor(type)
        ) {
            return@mapNotNull null
        }
        runCatching { type.create() }.getOrNull()?.takeIf(owner::accepts)
    }

internal fun sceneComponentInspector(
    key: String, history: UndoHistory,
    read: () -> Any?,
    owner: SceneObject? = null,
    change: (Any) -> Unit,
): InspectorTarget? {
    val value = read() ?: return null
    val descriptor = ComponentDescriptorRegistry.descriptorOrNull(value::class) ?: return null
    val serializer = ComponentJson.serializerOf(value) ?: return null
    return InspectorTarget(key, componentLabel(value), componentIcon(value), history = history) {
        val current = read() ?: return@InspectorTarget
        if (current is VfxNodeSpec) {
            val state = remember { VfxInspectorState() }
            DisposableEffect(state) {
                onDispose { RenderSystem.recordRenderCall { state.materialPreview.close() } }
            }
            val underEmitter = owner?.parent?.let { VfxBranch.settings(it) is VfxEmitterSpec } == true
            val editing = remember(key, owner, history, change) {
                SceneVfxNodeEditing(key, owner, history, change)
            }
            VfxNodeSpecFields(editing, state, current, underEmitter = underEmitter)
            return@InspectorTarget
        }
        val json = ComponentJson.encode(current) ?: return@InspectorTarget
        Column(tags = listOf("insp-body")) {
            ComponentLabels.componentDescription(serializer.descriptor)?.let { Hint(it) }
            AutoFields(descriptor.id, serializer.descriptor, json, "/$key") { changed ->
                ComponentJson.decode(serializer, changed)?.let(change)
            }
        }
    }
}

private class SceneVfxNodeEditing(
    override val fieldKey: String,
    private val owner: SceneObject?,
    override val history: UndoHistory,
    private val change: (Any) -> Unit,
) : VfxNodeEditing {
    override fun editSpec(spec: VfxNodeSpec, mergeKey: String?, label: UndoLabel?) = change(spec)

    override fun beamTargets(): List<Pair<SceneAddress, String>> {
        val node = owner ?: return emptyList()
        val root = generateSequence(node) { it.parent }.firstOrNull { VfxBranch.clock(it) != null }
            ?: node.enclosingSourceRoot()
        return collectVfxBeamTargets(root, exclude = node) { target -> node.targetAddressOf(target) }
    }

    override fun beginGesture() = history.begin()

    override fun endGesture() = history.commit()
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
                SceneEdit.Pose(node.address, node.editPoseData(), SceneTreeData.writePose(normalized)), "$key/pose"
            )
        }
    }
}

internal fun sceneNodeActivityItem(node: SceneObject, change: (SceneEdit.Enable) -> Unit): UiDropdownItem =
    UiDropdownItem("hollowengine.gui.rig_editor.${if (node.enabled) "visible" else "hidden"}".lang) {
        change(SceneEdit.Enable(node.address, node.enabled, !node.enabled))
    }

@OptIn(ExperimentalSerializationApi::class)
internal fun vfxNodeDescriptors(): List<ComponentDescriptor<*>> =
    ComponentDescriptorRegistry.mapNotNull { holder ->
        val type = holder.value
        if (ComponentLabels.isHidden(type.serializer.descriptor) || !VfxNodeSpec::class.java.isAssignableFrom(type.value.java)) {
            return@mapNotNull null
        }
        type
    }.sortedWith(
        compareBy<ComponentDescriptor<*>> { it.value != VfxEmitterSpec::class }
            .thenBy { ComponentLabels.componentName(it.id, it.serializer.descriptor) },
    )

internal object WorldSceneComponentEditor {
    private var editRevision by mutableIntStateOf(0)

    @OptIn(ExperimentalSerializationApi::class)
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
            "hollowengine.gui.rig_editor.attach_effect_part".lang,
            mark = UiMenuParts.icon(PartIcons.EFFECT),
            children = vfxNodeDescriptors().map { descriptor ->
                val label = ComponentLabels.componentName(descriptor.id, descriptor.serializer.descriptor)
                val icon = ComponentLabels.componentIcon(descriptor.serializer.descriptor) ?: VfxIcons.GROUP
                UiDropdownItem(label, mark = UiMenuParts.icon(icon)) {
                    val spec = runCatching { descriptor.create() as? VfxNodeSpec }.getOrNull() ?: return@UiDropdownItem
                    val prefab = VfxBranch.singleNodePrefab(spec)
                    insertBranch(entity, root, prefab.insertion(root, "effect"))
                }
            },
        )
        val types = sceneComponentChoices(root, syncOnly = true)
        val items =
            listOfNotNull(nodeMenu, effectMenu, SceneAssetDrop.pasteCopyItem(root) { insertBranch(entity, root, it) })
        if (types.isEmpty()) return items
        return items + listOf(
            UiDropdownItem(
                "hollowengine.gui.rig_editor.attach".lang,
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
        val insertion = SceneAssetDrop.mountInsertion(file, owner, linkPrefabs = false) ?: return false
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
            owner = owner,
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
        val items = ArrayList(addMenu(entity, node))
        items += sceneNodeActivityItem(node) { apply(entity, it) }
        if (canExtractBranch(entity, node)) {
            items += UiDropdownItem(
                "${WorldObjectEditing.LANG}.extract_to_world".lang,
                mark = UiMenuParts.icon(WorldObjectEditing.WORLD_ICON),
            ) { extractBranch(ref) }
        }
        if (node.createdId == null) return items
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

    fun canTransferBranch(source: PartRef, targetEntity: WorldObjectEntity, targetPart: PartRef?): Boolean {
        if (source.path.componentId != null || source.uuid == targetEntity.uuid) return false
        val sourceAddress = source.path.sceneAddress?.takeIf { it.importedPath.isEmpty() } ?: return false
        val sourceEntity = entity(source) ?: return false
        val sourceRoot = sourceEntity.sceneObjectOrNull ?: return false
        if (!SceneBranchTransfer.isTransferableBranch(sourceRoot, sourceAddress)) return false
        val branch = sourceRoot.resolveEditTarget(sourceAddress) ?: return false

        val targetRoot = targetEntity.sceneObjectOrNull ?: return false
        if (targetPart != null && (targetPart.path.componentId != null || targetPart.uuid != targetEntity.uuid)) return false
        val destination = targetPart?.path?.sceneAddress ?: targetRoot.address
        if (!SceneBranchTransfer.isValidDestination(targetRoot, destination)) return false
        return !SceneBranchTransfer.hasAnyCreatedIdConflict(branch, targetRoot.scene)
    }

    fun transferBranch(source: PartRef, targetEntity: WorldObjectEntity, targetPart: PartRef?): Boolean {
        if (!canTransferBranch(source, targetEntity, targetPart)) return false
        val sourceEntity = entity(source) ?: return false
        val branchId = source.path.sceneAddress?.takeIf { it.importedPath.isEmpty() }?.instanceId ?: return false
        val targetRoot = targetEntity.sceneObjectOrNull ?: return false
        val destination = targetPart?.path?.sceneAddress ?: targetRoot.address
        TransferWorldSceneBranchPacket(
            operationId = UUID.randomUUID(),
            sourceEntityId = sourceEntity.id,
            sourceEntityUuid = sourceEntity.uuid,
            branchId = branchId,
            targetEntityId = targetEntity.id,
            targetEntityUuid = targetEntity.uuid,
            targetParent = destination,
        ).send()
        return true
    }

    fun canExtractBranch(source: PartRef): Boolean {
        if (source.path.componentId != null) return false
        val address = source.path.sceneAddress?.takeIf { it.importedPath.isEmpty() } ?: return false
        val entity = entity(source) ?: return false
        val root = entity.sceneObjectOrNull ?: return false
        return SceneBranchTransfer.isTransferableBranch(root, address)
    }

    fun extractBranch(source: PartRef): Boolean {
        if (!canExtractBranch(source)) return false
        val sourceEntity = entity(source) ?: return false
        val branchId = source.path.sceneAddress?.takeIf { it.importedPath.isEmpty() }?.instanceId ?: return false
        ExtractWorldSceneBranchPacket(
            operationId = UUID.randomUUID(),
            sourceEntityId = sourceEntity.id,
            sourceEntityUuid = sourceEntity.uuid,
            branchId = branchId,
        ).send()
        return true
    }

    private fun canExtractBranch(entity: WorldObjectEntity, node: SceneObject): Boolean {
        val root = entity.sceneObjectOrNull ?: return false
        if (node === root || node.isRemoved) return false
        return node.createdId != null && node.parent != null && !node.isSynthetic && node.isPersistent
    }

    private fun moveNodes(ref: PartRef, destination: PartRef?): Triple<WorldObjectEntity, SceneObject, SceneObject>? {
        if (ref.path.componentId != null || ref.path.sceneAddress == null) return null
        val entity = entity(ref) ?: return null
        if (destination != null && (destination.uuid != ref.uuid || destination.path.componentId != null || destination.path.sceneAddress == null)) return null
        val node = owner(entity, ref.path) ?: return null
        if (node.createdId == null) return null
        val parent = if (destination == null) entity.sceneObject else owner(entity, destination.path) ?: return null
        if (generateSequence(parent) { it.parent }.any { it === node } || parent.children.any { it.name == node.name }) return null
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
