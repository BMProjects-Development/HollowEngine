package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.*
import com.mojang.blaze3d.systems.RenderSystem
import kotlinx.serialization.ExperimentalSerializationApi
import net.minecraft.client.Minecraft
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.client.editor.SceneGizmoHost
import ru.hollowhorizon.hollowengine.client.editor.SceneNodeGizmo
import ru.hollowhorizon.hollowengine.client.editor.WorldHistory
import ru.hollowhorizon.hollowengine.client.editor.WorldObjectEditing
import ru.hollowhorizon.hollowengine.client.history.SceneEditStep
import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.scene.findEnclosingModelMount
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.colliders.resolveNodeWorldTransform
import ru.hollowhorizon.hollowengine.common.entities.objects.*
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.util.*

internal fun componentLabel(value: Any): String {
    val type = ComponentDescriptorRegistry.descriptorOrNull(value::class)
    return type?.let { ComponentLabels.componentName(it.id, it.serializer.descriptor) }
        ?: value::class.simpleName.orEmpty()
}

internal fun componentIcon(value: Any): String {
    val serializer = ComponentDescriptorRegistry.descriptorOrNull(value::class)?.serializer
    return serializer?.descriptor?.let(ComponentLabels::componentIcon) ?: PartIcons.ATTACHMENT
}

internal fun sceneComponentChoices(owner: SceneObject, syncOnly: Boolean): List<Any> =
    ComponentDescriptorRegistry.mapNotNull { holder ->
        val type = holder.value
        if (syncOnly && type.syncPolicy != ComponentSyncPolicy.SYNC || ComponentLabels.isHidden(type.serializer.descriptor) || VfxNodeSpec::class.java.isAssignableFrom(
                type.value.java
            ) || !owner.canOfferInEditor(type)
        ) {
            return@mapNotNull null
        }
        runCatching { type.create() }.getOrNull()?.takeIf(owner::accepts)
    }

internal fun sceneComponentInspector(
    key: String, history: UndoHistory,
    read: () -> Any?,
    owner: SceneObject? = null,
    fieldFocus: (String) -> Unit = {},
    fieldDriven: (String) -> VfxDrivenValue? = { null },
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
            CompositionLocalProvider(
                LocalInspectorSceneOwner provides owner,
                LocalVfxFieldFocus provides fieldFocus,
                LocalVfxDriven provides fieldDriven,
            ) {
                VfxNodeSpecFields(editing, state, current, underEmitter = underEmitter)
            }
            return@InspectorTarget
        }
        val json = ComponentJson.encode(current) ?: return@InspectorTarget
        val bones = editorBonesFor(owner)
        var expanded by remember(key) { mutableStateOf(true) }
        CompositionLocalProvider(
            LocalInspectorSceneOwner provides owner,
            LocalEditorBones provides bones,
            LocalVfxFieldFocus provides fieldFocus,
            LocalVfxDriven provides fieldDriven,
        ) {
            CollapsibleSection(
                title = componentLabel(current),
                expanded = expanded,
                id = "$key-section",
                icon = componentIcon(current),
                onToggle = { expanded = !expanded },
            ) {
                ComponentLabels.componentDescription(serializer.descriptor)?.let { Hint(it) }
                AutoFields(descriptor.id, serializer.descriptor, json, "/$key") { changed ->
                    ComponentJson.decode(serializer, changed)?.let(change)
                }
            }
        }
    }
}

private fun editorBonesFor(owner: SceneObject?): List<String> {
    if (owner == null || owner.isRemoved) return emptyList()
    findEnclosingModelMount(owner)?.let { mount ->
        val poseNames =
            mount.scenePoseNodes.values.asSequence().filter { !it.isRemoved && it !== owner }.map { it.poseName }
                .filter { it.isNotBlank() }.distinct().sorted().toList()
        if (poseNames.isNotEmpty()) return poseNames
    }
    val root = owner.enclosingSourceRoot()
    val names = LinkedHashSet<String>()
    fun walk(node: SceneObject) {
        if (node.isRemoved) return
        if (node !== root && node !== owner && node.name.isNotBlank()) names += node.name
        node.children.forEach(::walk)
    }
    walk(root)
    return names.sorted()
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
        val root = node.enclosingSourceRoot()
        return collectVfxBeamTargets(root, exclude = node) { target -> node.targetAddressOf(target) }
    }

    override fun beginGesture() = history.begin()

    override fun endGesture() = history.commit()
}

internal fun sceneNodeInspector(
    key: String, node: SceneObject, history: UndoHistory,
    observe: () -> Any? = { null },
    change: (SceneEdit, String?) -> Unit,
): InspectorTarget = InspectorTarget(
    id = key,
    title = node.name,
    icon = WorldObjectParts.nodeIcon(node),
    history = history,
    headerContent = {
        observe()
        if (node.isRemoved) return@InspectorTarget
        NodeHead(
            name = node.name,
            enabled = node.enabled,
            canRename = node.createdId != null,
            rendererBadge = false,
            underEmitter = false,
            fieldKey = key,
            icon = WorldObjectParts.nodeIcon(node),
            onEnabled = { next ->
                if (node.enabled != next) {
                    change(SceneEdit.Enable(node.address, node.enabled, next), null)
                }
            },
            onRename = { name ->
                if (name.isNotBlank() && name != node.name) {
                    change(SceneEdit.Rename(node.address, node.name, name), null)
                }
            },
        )
    },
) {
    observe()
    if (node.isRemoved) return@InspectorTarget
    if (!node.isSynthetic) {
        SceneSourceSection(
            id = "$key/source",
            title = "hollowengine.gui.ide.objects.scene_source".lang,
            placeholder = "hollowengine.gui.ide.objects.scene_source_placeholder".lang,
            clearTooltip = "hollowengine.gui.ide.objects.scene_source_clear".lang,
            current = node.sceneSource?.location.orEmpty(),
            canUse = { path -> !node.hasSourceCycle(SceneSource(path)) },
        ) { next ->
            val nextSource = next?.let(::SceneSource)
            if (node.sceneSource != nextSource) {
                change(SceneEdit.Source(node.address, node.sceneSource, nextSource), null)
            }
        }
        Box(tags = listOf("insp-divider"))
    }
    var transformOpen by remember(key) { mutableStateOf(true) }
    val liveTransform = VfxBranch.nodeTransform(node)
    fun applyTransform(next: VfxTransform, mergeSuffix: String) {
        val normalized = TrsTransformF().apply {
            setCompositionOf(next.position, eulerRotationXyz(next.rotation), next.scale)
        }.copyValidatedPoseTo(TrsTransformF()) ?: return
        change(
            SceneEdit.Pose(node.address, node.editPoseData(), SceneTreeData.writePose(normalized)),
            "$key/pose:$mergeSuffix",
        )
    }
    CollapsibleSection(
        title = vfxText("section_transform"),
        expanded = transformOpen,
        id = "$key-transform",
        icon = VfxIcons.TRANSFORM,
        onToggle = { transformOpen = !transformOpen },
    ) {
        VfxFloat3Row(vfxText("position"), liveTransform.position, "position") {
            applyTransform(liveTransform.copy(position = it), "pos")
        }
        VfxFloat3Row(vfxText("rotation"), liveTransform.rotation, "rotation", step = 1.0) {
            applyTransform(liveTransform.copy(rotation = it), "rot")
        }
        VfxScaleRow(vfxText("scale"), liveTransform.scale, key = key, property = "scale") {
            applyTransform(liveTransform.copy(scale = it), "scale")
        }
    }
}

@Composable
internal fun SceneSourceSection(
    id: String,
    title: String,
    placeholder: String,
    clearTooltip: String,
    current: String,
    canUse: (String) -> Boolean = { true },
    onChange: (String?) -> Unit,
) {
    var draft by remember(current) { mutableStateOf(current) }
    Section(title, id = "$id-section") {
        Row(tags = listOf("insp-input-row")) {
            Box(modifier = Modifier.size(0.px, UiLength.Fit).grow(1f)) {
                AssetPathField(
                    value = draft,
                    label = title,
                    id = id,
                    candidates = { host ->
                        host.assets(HollowModelManager.allSupportedFormats + ScenePrefab.EXTENSION + VfxFormat.EXTENSION)
                    },
                    exists = ::hasPrefabOrModel,
                    placeholder = placeholder,
                ) { next ->
                    draft = next
                    val trimmed = next.trim()
                    if (trimmed.isEmpty()) {
                        onChange(null)
                    } else if (hasPrefabOrModel(trimmed) && canUse(trimmed)) {
                        onChange(trimmed)
                    }
                }
            }
            if (current.isNotEmpty()) {
                InspectorIconButton(
                    InspectorIcons.REMOVE,
                    clearTooltip,
                    id = "$id-clear",
                    tags = listOf("insp-pick-button"),
                ) {
                    draft = ""
                    onChange(null)
                }
            }
        }
    }
}

internal fun hasPrefabOrModel(path: String): Boolean =
    ScenePrefabs.parse(path)?.let { ScenePrefabs.get(it, LogicalSide.CLIENT) != null } == true

@OptIn(ExperimentalSerializationApi::class)
internal fun vfxNodeDescriptors(): List<ComponentDescriptor<*>> = ComponentDescriptorRegistry.mapNotNull { holder ->
    val type = holder.value
    if (ComponentLabels.isHidden(type.serializer.descriptor) || !VfxNodeSpec::class.java.isAssignableFrom(type.value.java)) {
        return@mapNotNull null
    }
    type
}.sortedWith(
    compareBy<ComponentDescriptor<*>> { it.value != VfxEmitterSpec::class }.thenBy {
            ComponentLabels.componentName(
                it.id,
                it.serializer.descriptor
            )
        },
)

internal object WorldSceneComponentEditor {
    private var editRevision by mutableIntStateOf(0)
    val revision: Int get() = editRevision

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
                        WorldObjectScene.expand(WorldObjectParts.rowId(entity.uuid, it))
                    }
                    WorldObjectParts.select(WorldSceneSelection(entity.id, entity.uuid, SceneAddress(id)))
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
                                WorldObjectScene.expand(WorldObjectParts.rowId(entity.uuid, it))
                            }
                            WorldObjectParts.select(WorldSceneSelection(entity.id, entity.uuid, root.address, id))
                        }
                    }
                },
            )
        )
    }

    fun placeAsset(file: HollowIdeFileDrag, entity: WorldObjectEntity, target: SceneAddress?): Boolean {
        val owner = if (target == null) entity.sceneObject else owner(entity, target) ?: return false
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
        if (owner !== entity.sceneObject) {
            WorldObjectScene.expand(WorldObjectParts.rowId(entity.uuid, owner.address))
        }
        WorldObjectParts.select(WorldSceneSelection(entity.id, entity.uuid, SceneAddress(edit.id)))
        return true
    }

    fun target(selection: WorldSceneSelection): InspectorTarget? {
        val entity = entity(selection) ?: return null
        val owner = owner(entity, selection.address) ?: return null
        val id = selection.componentId ?: return null
        return sceneComponentInspector(
            "scene-component-$id", WorldHistory.history,
            read = {
                editRevision
                WorldObjectScene.revisionOf(selection.uuid)
                owner.takeUnless { it.isRemoved }?.component(id)
            },
            owner = owner,
        ) {
            rewrite(entity, owner, id, it, "component")
        }
    }

    fun remove(selection: WorldSceneSelection): Boolean {
        val entity = entity(selection) ?: return false
        val owner = owner(entity, selection.address) ?: return false
        return edit(entity, owner, selection.componentId ?: return false, null)
    }

    fun nodeTarget(selection: WorldSceneSelection): InspectorTarget? {
        val entity = entity(selection) ?: return null
        val node = owner(entity, selection.address) ?: return null
        return sceneNodeInspector(
            "scene-node-${node.address}",
            node,
            WorldHistory.history,
            observe = {
                editRevision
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
        val items = ArrayList(addMenu(entity, node))
        if (canExtractBranch(entity, node)) {
            items += UiDropdownItem(
                "${WorldObjectEditing.LANG}.extract_to_world".lang,
                mark = UiMenuParts.icon(WorldObjectEditing.WORLD_ICON),
            ) { extractBranch(selection) }
        }
        if (node.createdId == null) return items
        return items + UiDropdownItem(
            "${WorldObjectEditing.LANG}.remove_node".lang, mark = UiMenuParts.icon(PartIcons.REMOVE)
        ) {
            if (removeNode(selection)) WorldObjectParts.clear()
        }
    }

    fun removeNode(selection: WorldSceneSelection): Boolean {
        val entity = entity(selection) ?: return false
        val node = owner(entity, selection.address) ?: return false
        return editNode(entity, node.parent ?: return false, node.createdId ?: return false, null)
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
        val sourceAddress = source.address.takeIf { it.importedPath.isEmpty() } ?: return false
        val sourceEntity = entity(source) ?: return false
        val sourceRoot = sourceEntity.sceneObjectOrNull ?: return false
        if (!SceneBranchTransfer.isTransferableBranch(sourceRoot, sourceAddress)) return false
        val branch = sourceRoot.resolveEditTarget(sourceAddress) ?: return false

        val targetRoot = targetEntity.sceneObjectOrNull ?: return false
        if (targetSelection != null && (!targetSelection.isNode || targetSelection.uuid != targetEntity.uuid)) return false
        val destination = targetSelection?.address ?: targetRoot.address
        if (!SceneBranchTransfer.isValidDestination(targetRoot, destination)) return false
        return !SceneBranchTransfer.hasAnyCreatedIdConflict(branch, targetRoot.scene)
    }

    fun transferBranch(
        source: WorldSceneSelection,
        targetEntity: WorldObjectEntity,
        targetSelection: WorldSceneSelection?,
    ): Boolean {
        if (!canTransferBranch(source, targetEntity, targetSelection)) return false
        val sourceEntity = entity(source) ?: return false
        val branchId = source.address.takeIf { it.importedPath.isEmpty() }?.instanceId ?: return false
        val targetRoot = targetEntity.sceneObjectOrNull ?: return false
        val destination = targetSelection?.address ?: targetRoot.address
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

    fun canExtractBranch(source: WorldSceneSelection): Boolean {
        if (!source.isNode) return false
        val address = source.address.takeIf { it.importedPath.isEmpty() } ?: return false
        val entity = entity(source) ?: return false
        val root = entity.sceneObjectOrNull ?: return false
        return SceneBranchTransfer.isTransferableBranch(root, address)
    }

    fun extractBranch(source: WorldSceneSelection): Boolean {
        if (!canExtractBranch(source)) return false
        val sourceEntity = entity(source) ?: return false
        val branchId = source.address.takeIf { it.importedPath.isEmpty() }?.instanceId ?: return false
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

    private fun moveNodes(
        selection: WorldSceneSelection,
        destination: WorldSceneSelection?,
    ): Triple<WorldObjectEntity, SceneObject, SceneObject>? {
        if (!selection.isNode) return null
        val entity = entity(selection) ?: return null
        if (destination != null && (destination.uuid != selection.uuid || !destination.isNode)) return null
        val node = owner(entity, selection.address) ?: return null
        if (node === entity.sceneObject || node.createdId == null) return null
        val parent = if (destination == null) entity.sceneObject else owner(entity, destination.address) ?: return null
        if (generateSequence(parent) { it.parent }.any { it === node } || parent.children.any { it.name == node.name }) return null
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
                    SceneEdit.Pose(node.address, node.editPoseData(), SceneTreeData.writePose(normalized)),
                    "pose:${node.address}"
                )
            }
        }, WorldObjectParts.encodePartKey(selection.address))
    }

    /** Returns a [SceneGizmoHost] editing [selection]'s world component state through undoable edits. */
    fun gizmoHost(selection: WorldSceneSelection, partialTick: Float): SceneGizmoHost? {
        val entity = entity(selection) ?: return null
        val root = entity.sceneObjectOrNull ?: return null
        val node = owner(entity, selection.address) ?: return null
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

    fun owner(entity: WorldObjectEntity, address: SceneAddress): SceneObject? =
        entity.sceneObjectOrNull?.resolveEditTarget(address)

    fun entity(selection: WorldSceneSelection): WorldObjectEntity? =
        (Minecraft.getInstance().level?.getEntity(selection.entityId) as? WorldObjectEntity)?.takeIf {
            it.uuid == selection.uuid
        }
}
