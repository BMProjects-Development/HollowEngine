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
import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.history.UndoStep
import ru.hollowhorizon.hollowengine.client.ui.UiEntityView
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOverlay
import ru.hollowhorizon.hollowengine.client.ui.ide.IdeInspectorHost
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentJson
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentLabels
import ru.hollowhorizon.hollowengine.client.ui.inspector.EditorAssetSources
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorAssetRequest
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorHost
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.network.HollowPacket
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeTypes
import ru.hollowhorizon.hollowengine.common.ui.net.CloseUiPacket
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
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
    val history = UndoHistory()

    private val mirrorScene = Scene(object : SceneContext by sceneContext, ComponentDocument {
        override val runsLifecycles = false
    })
    val sceneRoot: SceneObject? get() = roots.find { it.name == (snapshot.primary ?: ROOT_NAME) }
    val roots: List<SceneObject> get() = mirrorScene.children
    val sceneOwner: Scene get() = mirrorScene

    init { restore(initial) }

    var sceneRevision by mutableIntStateOf(0)
        private set

    var selectedAddress by mutableStateOf(SceneAddress.scene())
        private set

    val expandedNodes = mutableStateSetOf<SceneAddress>().apply { addAll(roots.map { it.address }) }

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

    val selectedNode: SceneObject?
        get() {
            sceneRevision
            return resolveNode(selectedAddress)
        }

    val isRootSelected: Boolean get() = selectedAddress.isScene

    val totalSceneNodes: Int
        get() {
            sceneRevision
            return roots.sumOf(::countPersistentNodes)
        }

    /** Virtual entity fields first on the root node, followed by the selected [SceneObject]'s components. */
    val entries: List<ComponentEntry>
        get() {
            sceneRevision
            val node = selectedNode ?: mirrorScene
            fun entriesFor(node: ComponentOwner) = node.components.entries.mapNotNull { (instanceId, value) ->
                if (VfxBranch.requiresOwnNode(value.componentClass.kotlin) || SceneComponentData.isUnknown(value)) {
                    return@mapNotNull null
                }
                val descriptor = ComponentRegistry.typeOf(value) ?: return@mapNotNull null
                if (ComponentLabels.isHidden(descriptor.codec.descriptor)) return@mapNotNull null
                entryOf(
                    component = value,
                    virtual = false,
                    instanceId = instanceId,
                    enabled = node.componentEnabled(instanceId),
                )
            }
            return if (node === mirrorScene) {
                snapshot.virtual.mapNotNull { entryOf(it, virtual = true) } + entriesFor(mirrorScene)
            } else {
                entriesFor(node)
            }
        }

    /** Component types that may be attached to [selectedNode]. */
    val addable: List<ComponentType<*>>
        get() {
            sceneRevision
            val node = selectedNode ?: mirrorScene
            val ownerType = entity?.javaClass ?: Entity::class.java
            return ComponentRegistry.map { it.value }.filter { descriptor ->
                if (VfxBranch.requiresOwnNode(descriptor.type)) return@filter false
                if (ComponentLabels.isHidden(descriptor.codec.descriptor)) return@filter false
                if (descriptor.rules.extensions.any { !it.java.isAssignableFrom(ownerType) && node.extensionOrNull(it) == null })
                    return@filter false
                node.canOfferInEditor(descriptor)
            }.sortedBy { it.id.toString() }
        }

    val attachedScripts: List<ScriptEditorInfo> get() = snapshot.attachedScripts

    val availableScripts: List<String>
        get() {
            val attached = snapshot.attachedScripts.mapTo(mutableSetOf(), ScriptEditorInfo::path)
            val host = entity
            return snapshot.availableScripts.filter { path ->
                if (path in attached) return@filter false
                val type = NodeTypes.lookup(path) ?: return@filter true
                host == null || NodeTypes.clientVersion(type.id) == null || NodeTypes.acceptsEntity(type, host, sceneRoot)
            }
        }

    fun selectNode(address: SceneAddress) {
        if (!address.isScene && resolveNode(address) == null) return
        selectedAddress = address
    }

    fun toggleExpanded(address: SceneAddress) {
        if (!expandedNodes.add(address)) expandedNodes.remove(address)
    }

    private val awaitingDefaults = mutableMapOf<Pair<SceneAddress, UUID>, (SceneEdit.Component) -> Unit>()

    fun accept(next: EntityEditorSnapshot) {
        if (next.entityId != entityId || next.entityUuid != snapshot.entityUuid) return
        snapshot = next
        restore(next)
        for ((key, receive) in awaitingDefaults.toMap()) {
            val (address, id) = key
            val owner = if (address.isScene) mirrorScene else resolveNode(address) ?: continue
            val actual = owner.editComponentData(id, false) ?: continue
            receive(SceneEdit.Component(address, id, null, actual))
            awaitingDefaults.remove(key)
        }
        if (resolveNode(selectedAddress) == null) selectedAddress = SceneAddress.scene()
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

    /** A local editor gesture already has its own packet and undo transaction. */
    internal fun previewVirtual(value: Any) {
        val id = ComponentJson.idOf(value) ?: return
        snapshot = snapshot.copy(virtual = snapshot.virtual.replacing(id, value))
    }

    fun update(entry: ComponentEntry, value: Any) {
        if (entry.virtual) {
            previewVirtual(value)
            sendPacket(SetEntityVirtualComponentPacket(entityId, value))
            return
        }
        val instanceId = entry.instanceId ?: return
        val node = (entry.value as? Component)?.ownerOrNull ?: selectedNode ?: mirrorScene
        if (node.isRemoved || node.component(instanceId) !== entry.value) return
        val before = node.editComponentData(instanceId, syncOnly = false) ?: return
        val after = SceneComponentData.encode(value, entry.enabled, syncOnly = false) ?: return
        if (before == after) return
        applySceneEdit(SceneEdit.Component(node.ownerAddress, instanceId, before, after))
    }

    fun setComponentEnabled(entry: ComponentEntry, enabled: Boolean) {
        if (entry.virtual) return
        val instanceId = entry.instanceId ?: return
        val node = (entry.value as? Component)?.ownerOrNull ?: selectedNode ?: mirrorScene
        if (node.isRemoved || node.component(instanceId) !== entry.value) return
        val current = node.component(instanceId) ?: return
        val before = node.editComponentData(instanceId, syncOnly = false) ?: return
        val after = SceneComponentData.encode(current, enabled, syncOnly = false) ?: return
        if (before == after) return
        applySceneEdit(SceneEdit.Component(node.ownerAddress, instanceId, before, after))
    }

    internal var driverToOpen by mutableStateOf<UUID?>(null)
        private set

    internal fun openDriver(node: SceneObject, id: UUID, config: ComponentConfig?) {
        if (node.scene !== mirrorScene || node.isRemoved) return
        if (config != null && !applySceneEdit(SceneEdit.Component(node.ownerAddress, id, null, config.encode(true)))) return
        selectNode(node.address)
        query = ""
        driverToOpen = id
    }

    internal fun driverOpened() { driverToOpen = null }

    fun add(descriptor: ComponentType<*>) {
        val node = selectedNode ?: mirrorScene
        val instanceId = UUID.randomUUID()
        val after = SceneComponentData.initial(descriptor)
        applySceneEdit(SceneEdit.Component(node.ownerAddress, instanceId, before = null, after = after))
    }

    fun remove(entry: ComponentEntry) {
        if (entry.virtual) return
        val instanceId = entry.instanceId ?: return
        val node = (entry.value as? Component)?.ownerOrNull ?: selectedNode ?: mirrorScene
        if (node.isRemoved || node.component(instanceId) !== entry.value) return
        val before = node.editComponentData(instanceId, syncOnly = false) ?: return
        applySceneEdit(SceneEdit.Component(node.ownerAddress, instanceId, before = before, after = null))
    }

    fun addChildNode(parent: SceneObject? = selectedNode, baseName: String = "Node"): Boolean {
        if (parent != null && ComponentHierarchy.childProblem(parent) != null) return false
        val name = nextChildName(parent, baseName)
        val branch = ScenePrefab.empty()
        val address = parent?.address ?: SceneAddress.scene()
        val edit = SceneEdit.Branch(address, name, before = null, after = branch)
        if (!applySceneEdit(edit)) return false
        expandedNodes += address
        selectedAddress = parent?.address?.child(name) ?: SceneAddress(listOf(name))
        return true
    }

    fun removeNode(node: SceneObject): Boolean {
        if (node === sceneRoot || node.isRemoved || node.isImported) return false
        val parent = node.parent?.address ?: SceneAddress.scene()
        val currentSelected = resolveNode(selectedAddress)
        val deletingSelection = currentSelected != null && isInSubtree(currentSelected, node)
        val edit = SceneEdit.Branch(parent, node.name, node.editBranchData(syncOnly = false), after = null)
        if (!applySceneEdit(edit)) return false
        if (deletingSelection) selectedAddress = parent
        return true
    }

    fun renameNode(node: SceneObject, nextName: String): Boolean {
        val trimmed = nextName.trim()
        if (trimmed.isEmpty() || node === sceneRoot || node.isImported || trimmed == node.name) return false
        val oldAddress = node.address
        if (!applySceneEdit(SceneEdit.Rename(oldAddress, node.name, trimmed))) return false
        if (selectedAddress == oldAddress) selectedAddress = node.address
        return true
    }

    fun setNodeEnabled(node: SceneObject, enabled: Boolean): Boolean {
        if (node.isRemoved || node.enabled == enabled) return false
        return applySceneEdit(SceneEdit.Enable(node.address, node.enabled, enabled))
    }

    fun setNodePose(node: SceneObject, pose: TrsTransformF): Boolean {
        if (node.isRemoved) return false
        val normalized = pose.copyValidatedPoseTo(TrsTransformF()) ?: return false
        val before = node.editPoseData()
        val after = SceneTransformSerializer.writePose(normalized)
        if (before == after) return false
        return applySceneEdit(SceneEdit.Pose(node.address, before, after))
    }

    fun nodePose(node: SceneObject): TrsTransformF =
        TrsTransformF().set(node.localTransform)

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
        if (!submit(edit)) return false
        var applied = edit
        if (edit is SceneEdit.Component && edit.before == null) {
            awaitingDefaults[edit.target to edit.id] = { applied = it }
        }
        history.record(object : UndoStep {
            override val label = UndoLabel.EDIT
            override fun undo() = submit(applied.inverse())
            override fun redo() = submit(applied)
        })
        return true
    }

    private fun submit(edit: SceneEdit): Boolean {
        if (mirrorScene.isClosed) return false
        val applied = runCatching { edit.applyTo(mirrorScene, syncOnly = false) }.getOrDefault(false)
        if (!applied) return false
        sceneRevision++
        sendPacket(EditEntityScenePacket(entityId, snapshot.entityUuid, edit))
        return true
    }

    fun setOwnerSource(source: SceneSource?) {
        if (snapshot.sceneSource == source) return
        sendPacket(EditEntityScenePacket(entityId, snapshot.entityUuid,
            SceneEdit.Source(SceneAddress.scene(), snapshot.sceneSource, source)))
    }

    private fun restore(state: EntityEditorSnapshot) {
        if (state.sceneData.ownerType == PrefabOwner.SCENE) {
            PrefabPlacement.replace(mirrorScene, state.sceneData)
        } else {
            val root = sceneRoot ?: mirrorScene.create(ROOT_NAME)
            PrefabOverrides.replace(root, state.sceneData, includeScene = true)
        }
    }

    private fun resolveNode(address: SceneAddress): SceneObject? =
        mirrorScene.resolve(address)?.takeUnless { it.isRemoved }

    private fun isInSubtree(node: SceneObject, ancestor: SceneObject): Boolean {
        var current: SceneObject? = node
        while (current != null) {
            if (current === ancestor) return true
            current = current.parent
        }
        return false
    }

    private fun nextChildName(parent: SceneObject?, baseName: String): String {
        val taken = (parent?.children ?: roots).mapTo(HashSet(), SceneObject::name)
        if (baseName !in taken) return baseName
        var suffix = 2
        while ("$baseName $suffix" in taken) suffix++
        return "$baseName $suffix"
    }

    private fun countPersistentNodes(node: SceneObject): Int {
        if (node.isRemoved || node.isSynthetic) return 0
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
