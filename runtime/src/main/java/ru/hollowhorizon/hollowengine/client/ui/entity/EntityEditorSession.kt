package ru.hollowhorizon.hollowengine.client.ui.entity

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject
import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.client.ui.UiEntityView
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOverlay
import ru.hollowhorizon.hollowengine.client.ui.ide.IdeInspectorHost
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentJson
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentLabels
import ru.hollowhorizon.hollowengine.client.ui.inspector.EditorAssetSources
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorAssetRequest
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorHost
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.network.HollowPacket
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScriptComponent
import ru.hollowhorizon.hollowengine.common.ui.net.CloseUiPacket
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeSpec
import java.util.UUID

internal enum class EntityEditorTab { COMPONENTS, SCRIPTS }

/** One editable component: its identity, optional scene component UUID, enabled state, and value. */
internal data class ComponentEntry(
    val id: ResourceLocation,
    val value: Any,
    val serializer: KSerializer<Any>,
    val virtual: Boolean,
    val instanceId: UUID? = null,
    val enabled: Boolean = true,
) {
    val json: JsonObject? get() = ComponentJson.encode(value)
}

/**
 * The client's live [SceneObject]-backed editing session for one entity, synchronizing
 * full server-side node hierarchies and non-`@Syncable` components via [SceneEdit] packets.
 */
@Stable
internal class EntityEditorSession(
    initial: EntityEditorSnapshot,
    private val sendPacket: (HollowPacket) -> Unit = { it.send() },
    private val sceneContext: SceneContext = SceneContext.CLIENT_DATA,
) : InspectorHost {
    var snapshot by mutableStateOf(initial)
        private set

    private val mirrorScene = Scene(sceneContext)
    var sceneRoot: SceneObject = createRoot(initial)
        private set

    var sceneRevision by mutableIntStateOf(0)
        private set

    var selectedAddress by mutableStateOf(sceneRoot.address)
        private set

    val expandedNodes = mutableStateSetOf<SceneAddress>(sceneRoot.address)

    var tab by mutableStateOf(EntityEditorTab.COMPONENTS)
    var query by mutableStateOf("")
    var searchOpen by mutableStateOf(false)
    var view by mutableStateOf(UiEntityView.Portrait)
    var autoRotate by mutableStateOf(false)
    var pendingPicker by mutableStateOf<InspectorAssetRequest?>(null)
    var slotSessionId by mutableStateOf<Int?>(null)
        private set

    /** How many answers the editor is still waiting for. */
    var pending by mutableStateOf(0)
        private set

    val isBusy: Boolean get() = pending > 0

    val entityId: Int get() = snapshot.entityId
    val entity: Entity? get() = runCatching { Minecraft.getInstance()?.level?.getEntity(entityId) }.getOrNull()

    val selectedNode: SceneObject
        get() {
            sceneRevision
            return resolveNode(selectedAddress) ?: sceneRoot
        }

    val isRootSelected: Boolean get() = selectedNode === sceneRoot

    val totalSceneNodes: Int
        get() {
            sceneRevision
            return countPersistentNodes(sceneRoot)
        }

    /** Virtual entity fields first on the root node, followed by the selected [SceneObject]'s components. */
    val entries: List<ComponentEntry>
        get() {
            sceneRevision
            val node = selectedNode
            val sceneEntries = node.persistedComponents().entries.mapNotNull { (instanceId, value) ->
                if (value is NodeScriptComponent || value is VfxNodeSpec || SceneComponentData.isUnknown(value)) {
                    return@mapNotNull null
                }
                val descriptor = ComponentDescriptorRegistry.descriptorOrNull(value::class) ?: return@mapNotNull null
                if (ComponentLabels.isHidden(descriptor.serializer.descriptor)) return@mapNotNull null
                entryOf(
                    component = value,
                    virtual = false,
                    instanceId = instanceId,
                    enabled = node.persistedComponentEnabled(instanceId),
                )
            }
            return if (node === sceneRoot) {
                snapshot.virtual.mapNotNull { entryOf(it, virtual = true) } + sceneEntries
            } else {
                sceneEntries
            }
        }

    /** Component descriptors that may be attached to [selectedNode]. */
    val addable: List<ComponentDescriptor<*>>
        get() {
            sceneRevision
            val node = selectedNode
            val isRoot = node === sceneRoot
            val presentTypes = node.persistedComponents().values.mapTo(HashSet()) { it::class }
            val ownerType = entity?.javaClass ?: Entity::class.java
            return ComponentDescriptorRegistry.map { it.value }.filter { descriptor ->
                if (descriptor.value == NodeScriptComponent::class ||
                    VfxNodeSpec::class.java.isAssignableFrom(descriptor.value.java)
                ) {
                    return@filter false
                }
                if (ComponentLabels.isHidden(descriptor.serializer.descriptor)) return@filter false
                if (descriptor.rules.rootOnly && !isRoot) return@filter false
                if (!descriptor.rules.matchesHostType(ownerType)) return@filter false
                if (descriptor.rules.isUnique && descriptor.value in presentTypes) return@filter false
                descriptor.rules.requires.all { req -> presentTypes.any { req.java.isAssignableFrom(it.java) } }
            }.sortedBy { it.id.toString() }
        }

    val attachedScripts: List<ScriptEditorInfo> get() = snapshot.attachedScripts

    val availableScripts: List<String>
        get() {
            val attached = snapshot.attachedScripts.mapTo(mutableSetOf(), ScriptEditorInfo::path)
            return snapshot.availableScripts.filter { it !in attached }
        }

    fun selectNode(address: SceneAddress) {
        if (resolveNode(address) == null) return
        selectedAddress = address
    }

    fun toggleExpanded(address: SceneAddress) {
        if (!expandedNodes.add(address)) expandedNodes.remove(address)
    }

    fun accept(next: EntityEditorSnapshot) {
        if (next.entityId != entityId) return
        snapshot = next
        val incomingRootId = next.sceneRootId.takeUnless { it == ZERO_UUID }
        if (incomingRootId != null && incomingRootId != sceneRoot.createdId) {
            val previous = sceneRoot
            sceneRoot = createRoot(next)
            previous.remove()
            selectedAddress = sceneRoot.address
            expandedNodes.clear()
            expandedNodes += sceneRoot.address
        } else {
            SceneTreeData.apply(sceneRoot, next.sceneData, syncOnly = false)
            if (resolveNode(selectedAddress) == null) selectedAddress = sceneRoot.address
        }
        sceneRevision++
        pending = 0
    }

    fun acceptSlots(session: Int) {
        slotSessionId = session
        pending = (pending - 1).coerceAtLeast(0)
    }

    fun closeSlots() {
        slotSessionId?.let { sendPacket(CloseUiPacket(it)) }
        slotSessionId = null
    }

    fun close() {
        closeSlots()
        if (!mirrorScene.isClosed) mirrorScene.close()
    }

    fun openSlots() {
        if (slotSessionId != null) return
        pending++
        sendPacket(RequestEntitySlotsPacket(entityId))
    }

    fun requestRefresh() {
        pending++
        sendPacket(RequestEntityEditorPacket(entityId))
    }

    fun update(entry: ComponentEntry, value: Any) {
        if (entry.virtual) {
            snapshot = snapshot.copy(virtual = snapshot.virtual.replacing(entry.id, value))
            sendPacket(SetEntityVirtualComponentPacket(entityId, value))
            return
        }
        val instanceId = entry.instanceId ?: return
        val node = selectedNode
        val before = node.editComponentData(instanceId, syncOnly = false) ?: return
        val after = SceneComponentData.encode(value, entry.enabled, syncOnly = false) ?: return
        if (before == after) return
        applySceneEdit(SceneEdit.Component(node.address, instanceId, before, after))
    }

    fun setComponentEnabled(entry: ComponentEntry, enabled: Boolean) {
        if (entry.virtual) return
        val instanceId = entry.instanceId ?: return
        val node = selectedNode
        val current = node.persistedComponent(instanceId) ?: return
        val before = node.editComponentData(instanceId, syncOnly = false) ?: return
        val after = SceneComponentData.encode(current, enabled, syncOnly = false) ?: return
        if (before == after) return
        applySceneEdit(SceneEdit.Component(node.address, instanceId, before, after))
    }

    fun add(descriptor: ComponentDescriptor<*>) {
        @Suppress("UNCHECKED_CAST") val serializer = descriptor.serializer as KSerializer<Any>
        val value = ComponentJson.defaultOf(serializer) ?: return
        val node = selectedNode
        val instanceId = UUID.randomUUID()
        val after = SceneComponentData.encode(value, enabled = true, syncOnly = false) ?: return
        applySceneEdit(SceneEdit.Component(node.address, instanceId, before = null, after = after))
    }

    fun remove(entry: ComponentEntry) {
        if (entry.virtual) return
        val instanceId = entry.instanceId ?: return
        val node = selectedNode
        val before = node.editComponentData(instanceId, syncOnly = false) ?: return
        applySceneEdit(SceneEdit.Component(node.address, instanceId, before = before, after = null))
    }

    fun addChildNode(parent: SceneObject = selectedNode, baseName: String = "Node"): Boolean {
        val id = UUID.randomUUID()
        val name = nextChildName(parent, baseName)
        val branch = Scene(sceneContext).use { temp ->
            val created = temp.create(name, id)
            SceneTreeData.writeNode(created, syncOnly = false)
        }
        val edit = SceneEdit.Branch(parent.address, id, before = null, after = branch)
        if (!applySceneEdit(edit)) return false
        expandedNodes += parent.address
        selectedAddress = SceneAddress(id)
        return true
    }

    fun removeNode(node: SceneObject): Boolean {
        if (node === sceneRoot || node.isRemoved) return false
        val id = node.createdId ?: return false
        val parent = node.parent ?: return false
        val currentSelected = resolveNode(selectedAddress)
        val deletingSelection = currentSelected != null && isInSubtree(currentSelected, node)
        val edit = SceneEdit.Branch(parent.address, id, node.editBranchData(syncOnly = false), after = null)
        if (!applySceneEdit(edit)) return false
        if (deletingSelection) selectedAddress = parent.address
        return true
    }

    fun renameNode(node: SceneObject, nextName: String): Boolean {
        val trimmed = nextName.trim()
        if (trimmed.isEmpty() || node === sceneRoot || node.createdId == null || trimmed == node.name) return false
        return applySceneEdit(SceneEdit.Rename(node.address, node.name, trimmed))
    }

    fun setNodeEnabled(node: SceneObject, enabled: Boolean): Boolean {
        if (node.isRemoved || node.enabled == enabled) return false
        return applySceneEdit(SceneEdit.Enable(node.address, node.enabled, enabled))
    }

    fun setNodePose(node: SceneObject, pose: TrsTransformF): Boolean {
        if (node.isRemoved) return false
        val normalized = pose.copyValidatedPoseTo(TrsTransformF()) ?: return false
        val before = node.editPoseData()
        val after = SceneTreeData.writePose(normalized)
        if (before == after) return false
        return applySceneEdit(SceneEdit.Pose(node.address, before, after))
    }

    fun nodePose(node: SceneObject): TrsTransformF =
        TrsTransformF().set(node.persistedTransformOrNull ?: node.baseTransform())

    fun setSceneSource(node: SceneObject, source: SceneSource?): Boolean {
        if (node.isRemoved || node.isSynthetic || node.sceneSource == source) return false
        if (source != null && node.hasSourceCycle(source)) return false
        return applySceneEdit(SceneEdit.Source(node.address, node.sceneSource, source))
    }

    fun attachScript(path: String) {
        pending++
        sendPacket(EntityNodeScriptPacket(entityId, path, attach = true))
    }

    fun detachScript(path: String) {
        pending++
        sendPacket(EntityNodeScriptPacket(entityId, path, attach = false))
    }

    fun updateScript(script: ScriptEditorInfo, values: JsonObject) {
        val text = values.toString()
        snapshot = snapshot.copy(
            attachedScripts = snapshot.attachedScripts.map {
                if (it.path == script.path) it.copy(values = text) else it
            },
        )
        sendPacket(SetEntityScriptValuesPacket(entityId, script.path, text))
    }

    override val canPickAssets: Boolean get() = true

    override fun pickAsset(request: InspectorAssetRequest) {
        pendingPicker = request
    }

    override val canOpenAssets: Boolean get() = HollowIdeOverlay.isAvailable()

    override fun openAsset(path: String): Boolean =
        if (HollowIdeOverlay.isAvailable()) IdeInspectorHost.openAsset(path) else false

    override fun canCreateAsset(extensions: List<String>): Boolean =
        HollowIdeOverlay.isAvailable() && IdeInspectorHost.canCreateAsset(extensions)

    override fun createAsset(extensions: List<String>, ownerAssetPath: String?): String? =
        if (HollowIdeOverlay.isAvailable()) IdeInspectorHost.createAsset(extensions, ownerAssetPath) else null

    override fun assets(extensions: List<String>): List<String> = extensions.flatMap { extension ->
        snapshot.scriptFiles.filter { it.endsWith(extension) } + EditorAssetSources.list(extension)
    }.distinct().sorted()

    val hasSlots: Boolean get() = snapshot.hasSlots

    private fun applySceneEdit(edit: SceneEdit): Boolean {
        val applied = runCatching { edit.applyTo(sceneRoot, syncOnly = false) }.getOrDefault(false)
        if (!applied) return false
        sceneRevision++
        sendPacket(EditEntityScenePacket(entityId, snapshot.entityUuid, edit))
        return true
    }

    private fun createRoot(state: EntityEditorSnapshot): SceneObject {
        val rootId = state.sceneRootId.takeUnless { it == ZERO_UUID } ?: UUID.randomUUID()
        return mirrorScene.create(ROOT_NAME, rootId).also { root ->
            SceneTreeData.apply(root, state.sceneData, syncOnly = false)
        }
    }

    private fun resolveNode(address: SceneAddress): SceneObject? =
        mirrorScene.resolve(address)?.takeUnless { it.isRemoved }?.takeIf { isInSubtree(it, sceneRoot) }

    private fun isInSubtree(node: SceneObject, ancestor: SceneObject): Boolean {
        var current: SceneObject? = node
        while (current != null) {
            if (current === ancestor) return true
            current = current.parent
        }
        return false
    }

    private fun nextChildName(parent: SceneObject, baseName: String): String {
        val taken = parent.children.mapTo(HashSet(), SceneObject::name)
        if (baseName !in taken) return baseName
        var suffix = 2
        while ("$baseName $suffix" in taken) suffix++
        return "$baseName $suffix"
    }

    private fun countPersistentNodes(node: SceneObject): Int {
        if (node.isRemoved || !node.isPersistent || node.isSynthetic) return 0
        var total = 1
        for (child in node.children) total += countPersistentNodes(child)
        return total
    }

    private fun entryOf(
        component: Any,
        virtual: Boolean,
        instanceId: UUID? = null,
        enabled: Boolean = true,
    ): ComponentEntry? {
        val id = ComponentJson.idOf(component) ?: return null
        val serializer = ComponentJson.serializerOf(component) ?: return null
        return ComponentEntry(id, component, serializer, virtual, instanceId, enabled)
    }

    private fun List<Any>.replacing(id: ResourceLocation, value: Any): List<Any> =
        map { if (ComponentJson.idOf(it) == id) value else it }

    private companion object {
        const val ROOT_NAME = "entity"
        val ZERO_UUID = UUID(0L, 0L)
    }
}
