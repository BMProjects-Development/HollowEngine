package ru.hollowhorizon.hollowengine.client.ui.ide

import kotlinx.serialization.ExperimentalSerializationApi
import net.minecraft.client.Minecraft
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.client.editor.SceneGizmoHost
import ru.hollowhorizon.hollowengine.client.editor.SceneNodeGizmo
import ru.hollowhorizon.hollowengine.client.editor.WorldHistory
import ru.hollowhorizon.hollowengine.client.editor.WorldObjectEditing
import ru.hollowhorizon.hollowengine.client.history.SceneEditStep
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.ui.ChangeSignal
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorTarget
import ru.hollowhorizon.hollowengine.client.ui.inspector.OpenDriver
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneOrNull
import ru.hollowhorizon.hollowengine.common.colliders.resolveNodeWorldTransform
import ru.hollowhorizon.hollowengine.common.entities.objects.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeSpec
import java.util.*
import ru.hollowhorizon.hollowengine.generated.Lang

internal object WorldSceneComponentEditor {
    private val changes = ChangeSignal()
    val revision: Int get() = changes.version

    @OptIn(ExperimentalSerializationApi::class)
    fun addMenu(entity: WorldObjectEntity, root: SceneObject? = entity.sceneObjectOrNull): List<UiDropdownItem> = buildList {
        val scene = entity.sceneOrNull ?: return@buildList
        if (root == null || root === entity.sceneObjectOrNull) {
            val sceneTypes = sceneComponentChoices(scene, syncOnly = true)
            if (sceneTypes.isNotEmpty()) add(UiDropdownItem(
                Lang.Hollowengine.Gui.RigEditor.ATTACH_SCENE.lang,
                mark = UiMenuParts.icon(PartIcons.ADD),
                children = componentTypeItems(sceneTypes) { value ->
                    val id = UUID.randomUUID()
                    val data = SceneComponentData.initial(value, syncOnly = true)
                    if (edit(entity, scene, id, data)) {
                        WorldObjectScene.expand(entity.uuid.toString())
                        WorldObjectParts.select(WorldSceneSelection(entity.id, entity.uuid, SceneAddress.scene(), id))
                    }
                },
            ))
        }
        if (root == null) return@buildList
        val ownerAddress = if (root === entity.sceneObjectOrNull) null else root.address
        val path = ComponentPath.of(root)
        if (path.childProblem() == null) add(
            UiDropdownItem("${WorldObjectEditing.LANG}.add_node".lang, mark = UiMenuParts.icon(PartIcons.NODE)) {
                var index = 1
                var name = "node_$index"
                while (root.children.any { it.name == name }) name = "node_${++index}"
                if (editNode(entity, root, name, ScenePrefab.empty())) {
                    WorldObjectScene.expand(entity.uuid.toString())
                    ownerAddress?.let {
                        WorldObjectScene.expand(WorldObjectParts.rowId(entity.uuid, it))
                    }
                    WorldObjectParts.select(WorldSceneSelection(entity.id, entity.uuid, root.address.child(name)))
                }
            },
        )
        val effects = vfxNodeDescriptors(path)
        if (effects.isNotEmpty()) add(
            UiDropdownItem(
                Lang.Hollowengine.Gui.RigEditor.ATTACH_EFFECT_PART.lang,
                mark = UiMenuParts.icon(PartIcons.EFFECT),
                children = componentTypeItems(effects) { descriptor ->
                    val prefab = VfxBranch.singleNodePrefab(descriptor)
                    insertBranch(entity, root, prefab.insertion(root, VfxBranch.defaultNodeName(descriptor.type)))
                },
            ),
        )
        SceneAssetDrop.pasteCopyItem(root) { insertBranch(entity, root, it) }?.let(::add)
        val types = sceneComponentChoices(root, syncOnly = true)
        if (types.isNotEmpty()) {
            add(
                UiDropdownItem(
                    Lang.Hollowengine.Gui.RigEditor.ATTACH.lang,
                    mark = UiMenuParts.icon(PartIcons.ADD),
                    children = componentTypeItems(types) { value ->
                        val id = UUID.randomUUID()
                        val data = SceneComponentData.initial(value, syncOnly = true)
                        if (edit(entity, root, id, data)) {
                            WorldObjectScene.expand(entity.uuid.toString())
                            ownerAddress?.let {
                                WorldObjectScene.expand(WorldObjectParts.rowId(entity.uuid, it))
                            }
                            WorldObjectParts.select(WorldSceneSelection(entity.id, entity.uuid, root.address, id))
                        }
                    },
                ),
            )
        }
    }

    fun placeAsset(file: HollowIdeFileDrag, entity: WorldObjectEntity, target: SceneAddress?): Boolean {
        val owner = (if (target == null) entity.sceneObjectOrNull else owner(entity, target)) ?: return false
        val insertion = SceneAssetDrop.mountInsertion(file, owner, linkPrefabs = false) ?: return false
        return insertBranch(entity, owner, insertion)
    }

    fun setSource(entity: WorldObjectEntity, node: SceneObject, source: SceneSource?): Boolean {
        if (node.isSynthetic || node.sceneSource == source) return false
        return apply(entity, SceneEdit.Source(node.address, node.sceneSource, source))
    }

    private fun insertBranch(entity: WorldObjectEntity, owner: SceneObject, edit: SceneEdit.Branch): Boolean {
        if (!apply(entity, edit)) return false
        WorldObjectScene.expand(entity.uuid.toString())
        if (owner !== entity.sceneObjectOrNull) {
            WorldObjectScene.expand(WorldObjectParts.rowId(entity.uuid, owner.address))
        }
        WorldObjectParts.select(WorldSceneSelection(entity.id, entity.uuid, edit.target.child(edit.name)))
        return true
    }

    private fun driverEditor(entity: WorldObjectEntity): OpenDriver = { owner, id, config ->
        if (!owner.isRemoved && (config == null || edit(entity, owner, id, config.encode(true)))) {
            WorldObjectScene.expand(entity.uuid.toString())
            generateSequence(owner) { it.parent }.forEach {
                WorldObjectScene.expand(WorldObjectParts.rowId(entity.uuid, it.address))
            }
            WorldObjectParts.select(WorldSceneSelection(entity.id, entity.uuid, owner.address, id))
        }
    }

    fun target(selection: WorldSceneSelection): InspectorTarget? {
        val entity = entity(selection) ?: return null
        val owner = entity.sceneOrNull?.resolveOwner(selection.address) ?: return null
        val id = selection.componentId ?: return null
        return sceneComponentInspector(
            "scene-component-$id", WorldHistory.history,
            read = {
                changes.observe()
                WorldObjectScene.revisionOf(selection.uuid)
                owner.takeUnless { it.isRemoved }?.component(id)
            },
            owner = owner,
            driverId = id,
            openDriver = driverEditor(entity),
            syncOnly = true,
        ) {
            rewrite(entity, owner, id, it, "component")
        }
    }

    fun remove(selection: WorldSceneSelection): Boolean {
        val entity = entity(selection) ?: return false
        val owner = entity.sceneOrNull?.resolveOwner(selection.address) ?: return false
        return edit(entity, owner, selection.componentId ?: return false, null)
    }

    fun nodeTarget(selection: WorldSceneSelection): InspectorTarget? {
        val entity = entity(selection) ?: return null
        val node = owner(entity, selection.address) ?: return null
        return sceneNodeInspector(
            "scene-node-${node.address}",
            node,
            WorldHistory.history,
            openDriver = driverEditor(entity),
            observe = {
                changes.observe()
                WorldObjectScene.revisionOf(selection.uuid)
            },
        ) { edit, mergeKey ->
            apply(entity, edit, mergeKey)
        }
    }

    fun isNodeEnabled(selection: WorldSceneSelection): Boolean? {
        val entity = entity(selection) ?: return null
        return owner(entity, selection.address)?.enabled
    }

    fun toggleNodeEnabled(selection: WorldSceneSelection) {
        val entity = entity(selection) ?: return
        val node = owner(entity, selection.address) ?: return
        apply(entity, SceneEdit.Enable(node.address, node.enabled, !node.enabled))
    }

    fun nodeMenu(selection: WorldSceneSelection): List<UiDropdownItem> {
        val entity = entity(selection) ?: return emptyList()
        val node = owner(entity, selection.address) ?: return emptyList()
        return buildList {
            addAll(addMenu(entity, node))
            if (canExtractBranch(entity, node)) {
                add(
                    UiDropdownItem(
                        "${WorldObjectEditing.LANG}.extract_to_world".lang,
                        mark = UiMenuParts.icon(WorldObjectEditing.WORLD_ICON),
                    ) { extractBranch(selection) },
                )
            }
            if (!node.isImported && node.parent != null) {
                add(
                    UiDropdownItem(
                        "${WorldObjectEditing.LANG}.remove_node".lang,
                        mark = UiMenuParts.icon(PartIcons.REMOVE),
                    ) {
                        if (removeNode(selection)) WorldObjectParts.clear()
                    },
                )
            }
        }
    }

    fun removeNode(selection: WorldSceneSelection): Boolean {
        val entity = entity(selection) ?: return false
        val node = owner(entity, selection.address) ?: return false
        if (node.isImported) return false
        return editNode(entity, node.parent ?: return false, node.name, null)
    }

    fun canMove(selection: WorldSceneSelection, destination: WorldSceneSelection?): Boolean =
        moveNodes(selection, destination) != null

    fun move(selection: WorldSceneSelection, destination: WorldSceneSelection?): Boolean {
        val (entity, node, parent) = moveNodes(selection, destination) ?: return false
        return apply(entity, SceneEdit.Move(node.address, node.parent?.address ?: return false, parent.address))
    }

    fun canTransferBranch(
        source: WorldSceneSelection,
        targetEntity: WorldObjectEntity,
        targetSelection: WorldSceneSelection?,
    ): Boolean {
        if (!source.isNode || source.uuid == targetEntity.uuid) return false
        val sourceEntity = entity(source) ?: return false
        val sourceRoot = sourceEntity.sceneObjectOrNull ?: return false
        if (!SceneBranchTransfer.isTransferableBranch(sourceRoot, source.address)) return false

        val targetRoot = targetEntity.sceneObjectOrNull ?: return false
        if (targetSelection != null && (!targetSelection.isNode || targetSelection.uuid != targetEntity.uuid)) return false
        val destination = targetSelection?.address ?: targetRoot.address
        val parent = targetRoot.resolveEditTarget(destination) ?: return false
        val branch = sourceRoot.resolveEditTarget(source.address) ?: return false
        return !parent.isSynthetic && ComponentHierarchy.placementProblem(branch, parent) == null
    }

    fun transferBranch(
        source: WorldSceneSelection,
        targetEntity: WorldObjectEntity,
        targetSelection: WorldSceneSelection?,
    ): Boolean {
        if (!canTransferBranch(source, targetEntity, targetSelection)) return false
        val sourceEntity = entity(source) ?: return false
        val targetRoot = targetEntity.sceneObjectOrNull ?: return false
        val destination = targetSelection?.address ?: targetRoot.address
        TransferWorldSceneBranchPacket(
            operationId = UUID.randomUUID(),
            sourceEntityId = sourceEntity.id,
            sourceEntityUuid = sourceEntity.uuid,
            branchAddress = source.address,
            targetEntityId = targetEntity.id,
            targetEntityUuid = targetEntity.uuid,
            targetParent = destination,
        ).send()
        return true
    }

    fun canExtractBranch(source: WorldSceneSelection): Boolean {
        if (!source.isNode) return false
        val entity = entity(source) ?: return false
        val root = entity.sceneObjectOrNull ?: return false
        return SceneBranchTransfer.canExtract(root, source.address)
    }

    fun extractBranch(source: WorldSceneSelection): Boolean {
        if (!canExtractBranch(source)) return false
        val sourceEntity = entity(source) ?: return false
        ExtractWorldSceneBranchPacket(
            operationId = UUID.randomUUID(),
            sourceEntityId = sourceEntity.id,
            sourceEntityUuid = sourceEntity.uuid,
            branchAddress = source.address,
        ).send()
        return true
    }

    private fun canExtractBranch(entity: WorldObjectEntity, node: SceneObject): Boolean {
        val root = entity.sceneObjectOrNull ?: return false
        return !node.isRemoved && SceneBranchTransfer.canExtract(root, node.address)
    }

    private fun moveNodes(
        selection: WorldSceneSelection,
        destination: WorldSceneSelection?,
    ): Triple<WorldObjectEntity, SceneObject, SceneObject>? {
        if (!selection.isNode) return null
        val entity = entity(selection) ?: return null
        if (destination != null && (destination.uuid != selection.uuid || !destination.isNode)) return null
        val node = owner(entity, selection.address) ?: return null
        if (node === entity.sceneObjectOrNull || node.isImported) return null
        val parent = (if (destination == null) entity.sceneObjectOrNull else owner(entity, destination.address)) ?: return null
        if (node.parent == null || node.placementRoot() !== parent.placementRoot()) return null
        if (generateSequence(parent) { it.parent }.any { it === node } || parent.children.any { it.name == node.name }) return null
        if (ComponentHierarchy.placementProblem(node, parent) != null) return null
        return Triple(entity, node, parent)
    }

    fun nodeGizmo(selection: WorldSceneSelection): SceneNodeGizmo? {
        val entity = entity(selection) ?: return null
        val node = owner(entity, selection.address) ?: return null
        return SceneNodeGizmo(entity, node, { transform ->
            if (!node.isRemoved) {
                val normalized = transform.copyValidatedPoseTo(TrsTransformF()) ?: return@SceneNodeGizmo
                apply(
                    entity,
                    SceneEdit.Pose(node.address, node.editPoseData(), SceneTransformSerializer.writePose(normalized)),
                    "pose:${node.address}",
                )
            }
        }, WorldObjectParts.encodePartKey(selection.address))
    }

    /** Returns a [SceneGizmoHost] editing [selection]'s world component state through undoable edits. */
    fun gizmoHost(selection: WorldSceneSelection, partialTick: Float): SceneGizmoHost? {
        val entity = entity(selection) ?: return null
        val node = owner(entity, selection.address) ?: return null
        val root = node.placementRoot()
        val worldTransform = resolveNodeWorldTransform(entity, partialTick).matrixF
        return object : SceneGizmoHost {
            override val root: SceneObject get() = root
            override val selectedNode: SceneObject get() = node
            override val selectedComponentId: UUID? get() = selection.componentId
            override val sceneToWorld = worldTransform

            override fun beginEdit() = WorldHistory.history.begin()

            override fun endEdit() {
                WorldHistory.history.commit()
                WorldObjectEditing.finishGizmo(entity)
            }

            override fun <T : Any> editComponent(node: SceneObject, componentId: UUID, next: T, mergeKey: String?) {
                if (node.isRemoved || entity.isRemoved) return
                rewrite(entity, node, componentId, next, mergeKey)
            }
        }
    }

    private fun rewrite(
        entity: WorldObjectEntity, owner: ComponentOwner, id: UUID, value: Any, mergeKey: String?,
        label: UndoLabel? = null, recorded: Boolean = true,
    ) {
        val next = SceneComponentData.encode(value, owner.componentEnabled(id), syncOnly = true) ?: return
        edit(entity, owner, id, next, mergeKey, label, recorded)
    }

    private fun edit(
        entity: WorldObjectEntity, owner: ComponentOwner, id: UUID, next: CompoundTag?, mergeKey: String? = null,
        label: UndoLabel? = null, recorded: Boolean = true,
    ): Boolean {
        if (owner.isRemoved) return false
        val edit = SceneEdit.Component(owner.ownerAddress, id, owner.editComponentData(id, syncOnly = true), next)
        return apply(entity, edit, mergeKey?.let { "$id/$it" }, label, recorded)
    }

    private fun editNode(entity: WorldObjectEntity, parent: SceneObject, name: String, next: ScenePrefab?): Boolean {
        if (parent.isRemoved) return false
        val before = parent.child(name)?.editBranchData(syncOnly = true)
        return apply(entity, SceneEdit.Branch(parent.address, name, before, next))
    }

    private fun apply(
        entity: WorldObjectEntity, edit: SceneEdit, mergeKey: String? = null,
        label: UndoLabel? = null, recorded: Boolean = true,
    ): Boolean {
        val operation = if (edit is SceneEdit.Branch) UUID.randomUUID() else null
        fun write(change: SceneEdit, restore: Boolean = false): Boolean {
            if (entity.isRemoved) return false
            val scene = entity.sceneOrNull ?: return false
            if (!runCatching { change.applyTo(scene, syncOnly = true) }.getOrDefault(false)) return false
            entity.onComponentsChanged()
            changes.markChanged()
            val sequence = AttachmentRegistry.attachments(entity).nextSceneEditSequence()
            EditWorldScenePacket(entity.id, entity.uuid, change, operation, restore, sequence).send()
            return true
        }

        if (edit == edit.inverse() || !write(edit)) return false
        if (recorded) {
            val scene = entity.sceneOrNull ?: return false
            val applied = if (edit is SceneEdit.Component && edit.target.isScene)
                edit.copy(after = scene.editComponentData(edit.id, true))
            else scene.resolve(edit.target)?.placementRoot()?.let { edit.withResult(it, syncOnly = true) } ?: edit
            WorldHistory.record(entity.id, SceneEditStep(scene, label ?: UndoLabel.EDIT, applied) {
                write(it, restore = it is SceneEdit.Branch && it.after != null)
            }, mergeKey)
        }
        return true
    }

    fun owner(entity: WorldObjectEntity, address: SceneAddress): SceneObject? =
        entity.sceneOrNull?.resolve(address)

    fun entity(selection: WorldSceneSelection): WorldObjectEntity? =
        (Minecraft.getInstance().level?.getEntity(selection.entityId) as? WorldObjectEntity)?.takeIf {
            it.uuid == selection.uuid
        }
}
