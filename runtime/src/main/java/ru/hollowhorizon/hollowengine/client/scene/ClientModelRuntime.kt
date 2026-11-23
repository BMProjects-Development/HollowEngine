package ru.hollowhorizon.hollowengine.client.scene

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.models.internal.ModelSceneInstance
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePipeline
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.models.internal.manager.ModelLoader
import ru.hollowhorizon.hollowengine.client.models.internal.manager.RigAssets
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.StaticGeometry
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.StaticSubmissions
import ru.hollowhorizon.hollowengine.client.models.internal.v2.MeshSurface
import ru.hollowhorizon.hollowengine.client.models.internal.v2.ModelInstanceMaterials
import ru.hollowhorizon.hollowengine.client.models.internal.v2.meshSurfaces
import ru.hollowhorizon.hollowengine.client.models.internal.v2.walkPoseNodes
import ru.hollowhorizon.hollowengine.common.attachments.components.Model
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.models.assetMeshComponentId as commonAssetMeshComponentId
import ru.hollowhorizon.hollowengine.common.models.rigComponentId as commonRigComponentId
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.util.*
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel

/**
 * Single client-side mounted model in a [Scene]: owns only its [ModelSceneInstance], asset reload tracking,
 * model-local [ModelInstanceMaterials], and default bone component bindings (`Mesh`, item slots, legacy `.rig`).
 *
 * Rendering is handled natively by [ru.hollowhorizon.hollowengine.client.models.internal.v2.ClientMesh] and
 * [ru.hollowhorizon.hollowengine.client.models.internal.extrusion.ClientMeshExtrusion] inside [RenderFrame].
 * Animation, montages, and IK are driven separately by [ModelPoseDriver] / [ClientModelAnimator].
 */
class ClientModelMount : ComponentLifecycle, AutoCloseable {
    private val owner: SceneObject?
    private val componentId: UUID?
    private var spec: Model?
    private val bindsDefaultComponents: Boolean
    private var reloadingFromArmature = false

    private var ownedScene: Scene? = null
    private var mountedRoot: SceneObject? = null
    private var instance: ModelSceneInstance? = null

    var flow: StateFlow<AssetModel> = EMPTY_MODEL_FLOW
        private set
    var location: ResourceLocation? = null
        private set

    private var active = false
    private var removed = false
    private var builtFor: AssetModel? = null
    private var rootNodes: List<SceneObject> = emptyList()
    private var allNodes: List<SceneObject> = emptyList()
    private var nodesByIndex: Map<Int, SceneObject> = emptyMap()
    private var observers: Map<SceneObject, NodeObserver> = emptyMap()
    private var importedComponents: Map<SceneObject, Set<UUID>> = emptyMap()
    private var dressedBy: Map<String, MaterialSource> = emptyMap()

    private var currentRig: ModelRig = ModelRig.EMPTY
    private var authoredRig: ModelRig? = null

    private var cachedSubmissionsGeometry: StaticGeometry? = null
    private var cachedSubmissions: StaticSubmissions? = null
    internal val posePipeline: PosePipeline = PosePipeline()
    private var ownPoseDriver: ModelPoseDriver? = null
    internal val poseDriver: ModelPoseDriver
        get() = ownPoseDriver ?: ModelPoseDriver(pipeline = posePipeline).also { ownPoseDriver = it }

    internal var materials: ModelInstanceMaterials = ModelInstanceMaterials(AssetModel.EMPTY)
        private set

    /** Incremented on every [rebuild]; lets [ClientMesh] refresh its bound [MeshSurface] in O(1). */
    internal var buildVersion: Int = 0
        private set

    internal var poseVersion: Int = 0
        private set

    private var manualAppearanceVersion: Int = 0
    val appearanceVersion: Int
        get() = manualAppearanceVersion + (mountedRoot?.branchRevision ?: 0)

    val sceneRoot: SceneObject
        get() = checkNotNull(mountedRoot) { "Model mount is not initialized" }

    val sceneInstance: ModelSceneInstance
        get() = checkNotNull(instance) { "Model mount is not initialized" }

    val isMounted: Boolean
        get() = mountedRoot?.let { !it.isRemoved } == true

    val model: AssetModel get() = builtFor ?: AssetModel.EMPTY
    val nodes: List<SceneObject> get() = rootNodes
    val scenePoseNodes: Map<Int, SceneObject> get() = nodesByIndex
    val modelMaterials: Set<PbrMaterial> get() = materials.values.toSet()
    val animations: Collection<AnimationClip> get() = model.animations
    val transform: TrsTransformF get() = sceneRoot.localTransform
    val globalMatrix: Mat4f get() = sceneRoot.worldTransform
    val triangles: Int
        get() = model.nodes.sumOf {
            it.mesh?.primitives?.sumOf { p ->
                (p.indices?.size ?: (p.positionsCount / 3)) / 3
            } ?: 0
        }
    val shapekeys: Int get() = model.nodes.sumOf { it.mesh?.primitives?.sumOf { p -> p.morphTargets.size } ?: 0 }

    var rig: ModelRig
        get() = currentRig
        set(value) {
            authoredRig = value
            val root = mountedRoot ?: return
            if (root.isRemoved || currentRig == value) return
            val materialsChanged = currentRig.materials != value.materials
            if (canUpdateRig(currentRig, value)) {
                sceneInstance.updateRigBoneRestTransforms(currentRig, value)
                currentRig = value
                respecComponents(value)
                sceneInstance.resetPose()
                sceneInstance.applyRigPose(value)
                sceneInstance.applyAuthoredConstraints()
                if (materialsChanged) dress()
                appearanceChanged()
            } else {
                builtFor?.let(::rebuild)
            }
        }

    /** Canonical `@Runtime` constructor invoked via `LambdaMetafactory` when [Model] is attached to a [SceneObject]. */
    constructor(owner: SceneObject, id: UUID, spec: Model) {
        this.owner = owner
        this.componentId = id
        this.spec = spec
        this.bindsDefaultComponents = true
    }

    /** Direct standalone/test mount constructor backed by an explicit [flow] and optional [root]. */
    internal constructor(
        flow: StateFlow<AssetModel>,
        location: ResourceLocation? = null,
        root: SceneObject? = null,
        bindsDefaultComponents: Boolean = true,
    ) {
        this.owner = null
        this.componentId = null
        this.spec = null
        this.bindsDefaultComponents = bindsDefaultComponents
        this.active = true
        val targetRoot = if (root != null) {
            root
        } else {
            val scene = Scene(ClientSceneContext())
            ownedScene = scene
            scene.create("model")
        }
        attachMount(flow, location, targetRoot)
    }

    override fun activate() {
        active = true
        if (owner == null) return
        if (!isMounted) {
            owner.scene.defer(::mountFromSpec)
        }
    }

    override fun change(value: Any) {
        val next = value as? Model ?: return
        val previous = spec
        spec = next
        if (previous?.model == next.model) {
            if (isMounted) rig = RigAssets.of(location).overlay(next.rig)
            return
        }
        val host = owner ?: return
        val hadMount = isMounted
        if (hadMount) {
            if (host.scene.isClosed) unmountCurrent()
            else host.scene.defer(::unmountCurrent)
        }
        if (active && !removed) host.scene.defer(::mountFromSpec)
    }

    override fun suspend() {
        active = false
    }

    override fun remove() {
        active = false
        removed = true
        val host = owner
        if (host != null && !host.scene.isClosed) {
            host.scene.defer(::close)
        } else {
            close()
        }
    }

    fun ensureReady() {
        val root = mountedRoot ?: return
        if (root.isRemoved) return
        val current = flow.value
        if (builtFor !== current) rebuild(current)
    }

    internal fun reloadAsset() {
        val root = mountedRoot ?: return
        if (root.isRemoved) return
        rebuild(flow.value)
    }

    internal fun detachPreservingChildren() {
        unmountCurrent(preserveChildren = true)
    }

    fun poseTarget(): PoseTarget = sceneInstance.poseTarget(rig)

    fun applyMaterials(overrides: Map<String, MaterialSource>) {
        dressedBy = overrides
        dress()
    }

    internal fun markPosed() {
        mountedRoot?.worldTransform
        poseVersion++
    }

    internal fun appearanceChanged() {
        manualAppearanceVersion++
    }

    internal fun staticSubmissions(geometry: StaticGeometry): StaticSubmissions {
        cachedSubmissions?.takeIf { cachedSubmissionsGeometry === geometry }?.let { return it }
        return StaticSubmissions(geometry).also {
            cachedSubmissionsGeometry = geometry
            cachedSubmissions = it
        }
    }

    fun findNode(name: String): SceneObject? {
        ensureReady()
        return allNodes.firstOrNull { it.poseName == name }
    }

    fun findNode(path: List<ScenePathSegment>): SceneObject? {
        ensureReady()
        return instance?.node(path)
    }

    fun child(name: String): SceneObject {
        ensureReady()
        return rootNodes.single { it.poseName == name }
    }

    fun meshesOf(node: SceneObject): List<MeshSurface> = node.meshSurfaces()

    fun calculateBounds(): Bounds3f? {
        ensureReady()
        val root = mountedRoot ?: return null
        return if (root.isRemoved) null else root.calculateBounds()
    }

    override fun close() {
        unmountCurrent()
        ownedScene?.let { scene ->
            ownedScene = null
            scene.close()
        }
    }

    private fun mountFromSpec() {
        val host = owner ?: return
        val binding = componentId ?: return
        val currentSpec = spec ?: return
        if (!active || removed || host.isRemoved || host.scene.isClosed) return
        if (isMounted) {
            rig = RigAssets.of(location).overlay(currentSpec.rig)
            return
        }
        unmountCurrent()
        if (host.hasSourceCycle(SceneSource(currentSpec.model))) {
            HollowEngine.LOGGER.warn("Skipping recursive model '{}'", currentSpec.model)
            return
        }
        val instanceKey = UUID.nameUUIDFromBytes("${host.address}/$binding".encodeToByteArray())
        val mountRoot = host.createModelMount(
            "geometry",
            modelMountId(instanceKey, currentSpec.model),
            modelMountId(binding, currentSpec.model),
            asset = currentSpec.model,
        )
        val (resolvedFlow, resolvedLocation) = resolveModelFlow(currentSpec.model)
        authoredRig = RigAssets.of(resolvedLocation).overlay(currentSpec.rig)
        attachMount(resolvedFlow, resolvedLocation, mountRoot)
    }

    private fun attachMount(flow: StateFlow<AssetModel>, location: ResourceLocation?, root: SceneObject) {
        this.flow = flow
        this.location = location
        this.mountedRoot = root
        this.instance = ModelSceneInstance.mount(root, AssetModel.EMPTY)
        this.currentRig = authoredRig ?: RigAssets.of(location)
        registerMount(root, this)
        rebuild(flow.value)
    }

    private fun unmountCurrent(preserveChildren: Boolean = false) {
        val root = mountedRoot
        val currentInstance = instance
        val previousComponents = importedComponents
        mountedRoot = null
        instance = null
        ownPoseDriver?.reset()
        ownPoseDriver = null
        posePipeline.clear()
        try {
            clearObservers()
        } finally {
            if (root != null) unregisterMount(root, this)
            rootNodes = emptyList()
            allNodes = emptyList()
            nodesByIndex = emptyMap()
            importedComponents = emptyMap()
            builtFor = null
            cachedSubmissionsGeometry = null
            cachedSubmissions = null
            if (!preserveChildren && currentInstance != null && root != null && !root.isRemoved && !root.scene.isClosed) {
                if (owner != null && root.isModelMount || ownedScene != null) {
                    currentInstance.close()
                    if (owner != null && root.isModelMount && !root.isRemoved) root.remove()
                } else if (bindsDefaultComponents) {
                    for ((node, ids) in previousComponents) {
                        if (!node.isRemoved) ids.forEach(node::removeDefaultComponent)
                    }
                    currentInstance.clearImported()
                } else {
                    root.hasMountedModel = false
                }
            }
        }
    }

    private fun rebuild(nextModel: AssetModel) {
        val root = mountedRoot ?: return
        val currentInstance = instance ?: return
        if (root.isRemoved) return
        val assetLocation = location
        if (!bindsDefaultComponents &&
            !reloadingFromArmature &&
            nextModel !== AssetModel.EMPTY &&
            assetLocation != null &&
            root.sceneSource != null &&
            (!root.sourceReady || ModelPrefabImporter.isCachedModelStale(assetLocation, nextModel))
        ) {
            ModelPrefabImporter.invalidate(assetLocation)
            reloadingFromArmature = true
            try {
                root.reloadSceneSource()
            } finally {
                reloadingFromArmature = false
            }
            return
        }
        val nextRig = authoredRig ?: RigAssets.of(assetLocation)
        if (currentInstance.model !== nextModel) {
            if (root.isModelMount) SceneTreeData.retainMountForReload(root)
            else if (bindsDefaultComponents) SceneTreeData.retainSourceOverrides(root)
            currentInstance.reload(nextModel)
                .forEach { HollowEngine.LOGGER.warn("Model reload removed scene node {}", it) }
        }
        currentInstance.setRigBones(nextRig)
            .forEach { HollowEngine.LOGGER.warn("Rig rebuild removed scene subtree '{}'", it) }

        clearObservers()
        currentRig = nextRig
        builtFor = nextModel
        materials = ModelInstanceMaterials(nextModel)
        cachedSubmissionsGeometry = null
        cachedSubmissions = null
        rootNodes = preparePoseNodes(currentInstance)
        allNodes = rootNodes.flatMap { it.walkPoseNodes() }
        nodesByIndex = allNodes.associateBy { it.poseIndex }

        val builtObservers = LinkedHashMap<SceneObject, NodeObserver>()
        for (node in allNodes) {
            val bone = nextRig.bone(node.poseName)
            if (bone?.hidden == true) node.setModelVisibility(false)
            val observer = NodeObserver(node)
            node.observe(observer)
            builtObservers[node] = observer
        }
        observers = builtObservers
        buildVersion++
        if (bindsDefaultComponents) {
            bindComponents(root, currentInstance, nextRig, ready = assetLocation == null || nextModel !== AssetModel.EMPTY)
        }
        dress()
        currentInstance.resetPose()
        currentInstance.applyRigPose(nextRig)
        currentInstance.applyAuthoredConstraints()
    }

    private fun preparePoseNodes(currentInstance: ModelSceneInstance): List<SceneObject> = buildList {
        for (node in currentInstance.poseNodesByIndex.values) {
            val definition = node.source as NodeDefinition
            val parent = node.poseParent
            node.setModelVisibility(definition.visible && parent?.modelVisible != false, includeChildren = false)
            if (parent == null) add(node)
        }
    }

    private fun bindComponents(root: SceneObject, currentInstance: ModelSceneInstance, rig: ModelRig, ready: Boolean) {
        val assetId = location?.toString().orEmpty()
        val retained = buildMap<SceneObject, Set<UUID>> {
            for ((node, entries) in collectModelDefaultComponents(root, currentInstance, assetId, rig)) {
                if (entries.isEmpty()) continue
                val ids = LinkedHashSet<UUID>()
                for ((id, component) in entries) {
                    if (!node.accepts(component)) continue
                    node.setDefaultComponent(id, component)
                    ids += id
                }
                if (ids.isNotEmpty()) put(node, ids)
            }
        }
        for ((node, ids) in importedComponents) {
            if (!node.isRemoved) {
                val keep = retained[node].orEmpty()
                for (id in ids) if (id !in keep) node.removeDefaultComponent(id)
            }
        }
        importedComponents = retained
        if (ready) {
            if (root.isModelMount) {
                SceneTreeData.activateMount(root, syncOnly = root.deferredSyncOnly)
                root.deferredSyncOnly = false
            } else if (!root.sourceReady) {
                root.sourceReady = true
                SceneTreeData.applyDeferredOverrides(root, root.deferredSyncOnly)
                root.deferredSyncOnly = false
            }
        }
    }

    private fun respecComponents(rig: ModelRig) {
        val root = mountedRoot ?: return
        val currentInstance = instance ?: return
        val assetId = location?.toString().orEmpty()
        for ((node, entries) in collectModelDefaultComponents(root, currentInstance, assetId, rig)) {
            if (node.isRemoved) continue
            for ((id, component) in entries) {
                if (!node.accepts(component)) continue
                node.setDefaultComponent(id, component)
            }
        }
    }

    private fun dress() {
        materials.apply(dressedBy + currentRig.materials)
        appearanceChanged()
    }

    private fun clearObservers() {
        for ((node, observer) in observers) node.unobserve(observer)
        observers = emptyMap()
    }

    private fun sceneNodeRemoved(node: SceneObject) {
        observers[node]?.let { node.unobserve(it) }
        observers = observers - node
        if (rootNodes.any { it === node }) rootNodes = rootNodes.filterNot { it === node }
        if (allNodes.any { it === node }) {
            allNodes = allNodes.filterNot { it === node }
            val index = node.poseIndex
            if (nodesByIndex[index] === node) nodesByIndex = nodesByIndex - index
            instance?.forgetPose(index, node)
            appearanceChanged()
        }
    }

    private inner class NodeObserver(private val node: SceneObject) : SceneObjectObserver {
        override fun onActivityChanged(active: Boolean) {
            appearanceChanged()
        }

        override fun onRemoved() {
            appearanceChanged()
            sceneNodeRemoved(node)
        }
    }

    companion object {
        private val EMPTY_MODEL_FLOW: StateFlow<AssetModel> = MutableStateFlow(AssetModel.EMPTY)
        private val mountsByRoot = IdentityHashMap<SceneObject, ClientModelMount>()

        private fun registerMount(root: SceneObject, mount: ClientModelMount) {
            mountsByRoot[root] = mount
        }

        private fun unregisterMount(root: SceneObject, mount: ClientModelMount) {
            if (mountsByRoot[root] === mount) mountsByRoot.remove(root)
        }

        internal fun ofRoot(root: SceneObject): ClientModelMount? = mountsByRoot[root]

        /** Mounts a [ModelArmature] onto an already prefab-populated [owner] without owning default components. */
        internal fun mountArmature(owner: SceneObject, asset: String): ClientModelMount {
            val (resolvedFlow, resolvedLocation) = resolveModelFlow(asset)
            return ClientModelMount(resolvedFlow, location = resolvedLocation, root = owner, bindsDefaultComponents = false)
        }

        internal fun ensureClientImporterHooks() {
            if (ModelPrefabImporter.clientModelProvider == null) {
                ModelPrefabImporter.clientModelProvider = { location ->
                    testModelFlowResolver?.invoke(location.toString())?.value?.takeIf { it !== AssetModel.EMPTY }
                        ?: runCatching { HollowModelManager.getLoadedOrNull(location) }.getOrNull()
                }
            }
            if (ModelPrefabImporter.clientPendingCheck == null) {
                ModelPrefabImporter.clientPendingCheck = { location ->
                    testModelFlowResolver?.invoke(location.toString())?.value === AssetModel.EMPTY
                }
            }
            if (ModelPrefabImporter.clientAsyncModelAvailable == null) {
                ModelPrefabImporter.clientAsyncModelAvailable = { location ->
                    testModelFlowResolver?.invoke(location.toString()) != null ||
                        ModelResourceIO.exists(location) ||
                        runCatching { HollowModelManager.hasResource(location) }.getOrDefault(false)
                }
            }
        }
    }
}

/**
 * Client-side `@Runtime` lifecycle bound to [ModelArmature]: drives animation, skinning, materials,
 * and async client model reload sync without owning the prefab's node tree or default components.
 */
class ClientModelArmature(
    private val owner: SceneObject,
    @Suppress("unused")
    private val id: UUID,
    private var spec: ModelArmature,
) : ComponentLifecycle, ArmatureLifecycle {
    internal var mount: ClientModelMount? = null
        private set
    private var active = false
    private var removed = false

    override fun activate() {
        active = true
        if (!removed && mount == null && !owner.isRemoved && !owner.scene.isClosed) {
            owner.scene.defer(::mountArmature)
        }
    }

    override fun change(value: Any) {
        val next = value as? ModelArmature ?: return
        if (next.model == spec.model) return
        spec = next
        if (!owner.isRemoved && !owner.scene.isClosed) {
            owner.scene.defer(::remountArmature)
        }
    }

    override fun suspend() {
        active = false
    }

    override fun remove() {
        active = false
        removed = true
        val current = mount
        mount = null
        if (current != null) {
            if (owner.scene.isClosed) {
                current.close()
            } else {
                owner.scene.defer { current.close() }
            }
        } else if (!owner.isRemoved) {
            owner.hasMountedModel = false
        }
    }

    override fun syncArmatureAfterPrefabReload() {
        if (!active || removed || owner.isRemoved || owner.scene.isClosed) return
        val current = mount
        if (current != null && current.isMounted) {
            current.reloadAsset()
        } else {
            owner.scene.defer(::mountArmature)
        }
    }

    private fun mountArmature() {
        if (!active || removed || owner.isRemoved || owner.scene.isClosed || mount != null) return
        ClientModelMount.ensureClientImporterHooks()
        mount = ClientModelMount.mountArmature(owner, spec.model)
    }

    private fun remountArmature() {
        val current = mount
        mount = null
        current?.close()
        mountArmature()
    }
}

fun mountModelAsset(model: String, root: SceneObject? = null): ClientModelMount {
    val (flow, location) = resolveModelFlow(model)
    return ClientModelMount(flow, location = location, root = root)
}

fun mountModelAsset(location: ResourceLocation, root: SceneObject? = null): ClientModelMount =
    ClientModelMount(HollowModelManager.getOrCreate(location), location = location, root = root)

fun mountModelFlow(
    flow: StateFlow<AssetModel>,
    location: ResourceLocation? = null,
    root: SceneObject? = null,
): ClientModelMount = ClientModelMount(flow, location = location, root = root)

internal var testModelFlowResolver: ((String) -> StateFlow<AssetModel>?)? = null

private fun resolveModelFlow(model: String): Pair<StateFlow<AssetModel>, ResourceLocation?> {
    if (model.isBlank()) return MutableStateFlow(AssetModel.EMPTY) to null
    testModelFlowResolver?.invoke(model)?.let { flow ->
        return flow to ResourceLocation.tryParse(model)
    }
    ModelPrefabImporter.testModelResolver?.invoke(model)?.let { resolved ->
        return MutableStateFlow(resolved) to ResourceLocation.tryParse(model)
    }
    val location = ResourceLocation.tryParse(model) ?: run {
        HollowEngine.LOGGER.warn("Model path '{}' is not a valid resource location, using the fallback", model)
        ModelLoader.FALLBACK_MODEL
    }
    return HollowModelManager.getOrCreate(location) to location
}

internal fun findEnclosingModelMount(node: SceneObject): ClientModelMount? {
    var current: SceneObject? = node
    while (current != null) {
        ClientModelMount.ofRoot(current)?.let { return it }
        current = current.physicalParent
    }
    return null
}

internal fun SceneObject.modelMountOf(id: UUID): ClientModelMount? = when (val lifecycle = componentLifecycle(id)) {
    is ClientModelMount -> lifecycle.takeIf { it.isMounted }
    is ClientModelArmature -> lifecycle.mount?.takeIf { it.isMounted }
    else -> null
}

internal fun SceneObject.firstActiveModelMount(): ClientModelMount? {
    for (id in components.keys) {
        if (!componentEnabled(id)) continue
        modelMountOf(id)?.let { return it }
    }
    return null
}

/**
 * Resolves the single active [ClientModelMount] targeted by [targetAddress] from [owner]
 * (or on [owner] itself when [targetAddress] is null).
 */
internal fun resolveTargetModelMount(owner: SceneObject, targetAddress: SceneAddress?): ClientModelMount? {
    if (owner.isRemoved || !owner.isActive || owner.scene.isClosed) return null
    val targetNode = if (targetAddress == null) owner else owner.resolveAddress(targetAddress) ?: return null

    if (targetNode.isRemoved || !targetNode.isActive) return null
    ClientModelMount.ofRoot(targetNode)?.takeIf { it.isMounted }?.let { return it }
    targetNode.firstActiveModelMount()?.let { return it }
    targetNode.physicalChildren.firstNotNullOfOrNull { child ->
        if (child.isModelMount) ClientModelMount.ofRoot(child)?.takeIf { it.isMounted } else null
    }?.let { return it }
    return if (targetAddress != null) findEnclosingModelMount(targetNode)?.takeIf { it.isMounted } else null
}

/** Resolves the mounted [ClientModelMount] backing this [SceneModelRef], if mounted. */
internal fun SceneModelRef.resolveClientMount(): ClientModelMount? =
    if (binding != null) owner.modelMountOf(binding)
    else ClientModelMount.ofRoot(owner)?.takeIf { it.isMounted }

/** Collects every active [ClientModelMount] in this branch ([ModelArmature] and legacy [Model] components). */
internal fun SceneObject.activeModelMounts(): List<ClientModelMount> = buildList {
    fun visit(node: SceneObject) {
        if (node.isRemoved || !node.isActive) return
        ClientModelMount.ofRoot(node)?.takeIf { it.isMounted }?.let(::add)
        for (child in node.physicalChildren) visit(child)
    }
    visit(this@activeModelMounts)
}

/** Ensures every active [ClientModelMount] in this branch has synced its latest loaded asset. */
internal fun SceneObject.ensureModelsReady() {
    if (!isActive) return
    ClientModelMount.ofRoot(this)?.takeIf { it.isMounted }?.ensureReady()
    for (id in components.keys.toList()) {
        if (!componentEnabled(id)) continue
        modelMountOf(id)?.ensureReady()
    }
    for (child in physicalChildren.toList()) child.ensureModelsReady()
}

internal fun rigComponentId(rigId: String): UUID = commonRigComponentId(rigId)

internal fun assetMeshComponentId(primitiveIndex: Int): UUID = commonAssetMeshComponentId(primitiveIndex)

private fun canUpdateRig(current: ModelRig, next: ModelRig): Boolean {
    if (current.bones.keys != next.bones.keys) return false
    if (!canUpdateAttachments(current.attachments, next.attachments)) return false
    for ((name, before) in current.bones) {
        val after = next.bones.getValue(name)
        if (before.alias != after.alias || before.hidden != after.hidden || before.material != after.material) return false
        if ((before.origin == null) != (after.origin == null) || before.origin?.parent != after.origin?.parent) return false
        if (!canUpdateAttachments(before.attachments, after.attachments)) return false
    }
    return true
}

private fun canUpdateAttachments(current: List<Any>, next: List<Any>): Boolean =
    current.size == next.size && current.indices.all { index ->
        val before = current[index]
        val after = next[index]
        before === after || (before::class == after::class && before.rigId == after.rigId)
    }
