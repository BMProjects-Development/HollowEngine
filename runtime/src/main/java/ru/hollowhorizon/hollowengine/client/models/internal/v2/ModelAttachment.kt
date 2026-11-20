package ru.hollowhorizon.hollowengine.client.models.internal.v2

import com.mojang.blaze3d.systems.RenderSystem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4dc
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.models.internal.Material
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.client.models.internal.extrusion.meshExtrusionMargin
import ru.hollowhorizon.hollowengine.client.models.internal.extrusion.meshExtrusions
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.models.internal.manager.ModelLoader
import ru.hollowhorizon.hollowengine.client.models.internal.manager.RigAssets
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.*
import ru.hollowhorizon.hollowengine.client.render.RenderFrames
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.hasModelEffects
import ru.hollowhorizon.hollowengine.client.scene.poseChildModels
import ru.hollowhorizon.hollowengine.client.scene.renderChildModels
import ru.hollowhorizon.hollowengine.client.sounds.sounds
import ru.hollowhorizon.hollowengine.client.ui.panels.uiPanels
import ru.hollowhorizon.hollowengine.client.vfx.vfx
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.SceneObjectObserver
import ru.hollowhorizon.hollowengine.common.scene.ScenePathSegment
import ru.hollowhorizon.hollowengine.common.scene.accepts
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanelAttachmentSpec
import ru.hollowhorizon.hollowengine.common.utils.math.*
import java.util.*

/**
 * The model at [model] or fallback; a blank path is a model with no geometry, which only carries what
 * hangs on the model itself.
 */
fun ModelAttachment(model: String): ModelAttachment = loadModelAttachment(model)

internal fun loadModelAttachment(
    model: String,
    root: SceneObject? = null,
    collectSceneSystems: Boolean = true,
): ModelAttachment {
    if (model.isBlank()) return ModelAttachment(
        MutableStateFlow(Model.EMPTY),
        root = root,
        collectSceneSystems = collectSceneSystems,
    )
    val location = ResourceLocation.tryParse(model) ?: run {
        HollowEngine.LOGGER.warn("Model path '{}' is not a valid resource location, using the fallback", model)
        ModelLoader.FALLBACK_MODEL
    }
    return ModelAttachment(
        HollowModelManager.getOrCreate(location),
        location = location,
        root = root,
        collectSceneSystems = collectSceneSystems,
    )
}

fun ModelAttachment(location: ResourceLocation): ModelAttachment =
    ModelAttachment(HollowModelManager.getOrCreate(location), location = location)

/**
 * One rendered instance of a model: its scene nodes, materials, mesh surfaces and draw commands.
 */
class ModelAttachment(
    val flow: StateFlow<Model>,
    var entity: LivingEntity? = null,
    val location: ResourceLocation? = null,
    root: SceneObject? = null,
    collectSceneSystems: Boolean = true,
) : AutoCloseable {
    private val renderScene = ModelRenderScene.create(flow.value, root, collectSceneSystems, location?.toString())
    val sceneRoot: SceneObject get() = renderScene.root
    internal val branchRevision: Int get() = sceneRoot.branchRevision
    internal val parentWorldVersion: Int
        get() = (sceneRoot.physicalParent?.worldVersion ?: 0) * 31 + sceneRoot.localTransform.modCount
    val transform: TrsTransformF get() = sceneRoot.localTransform
    val globalMatrix: Mat4f get() = sceneRoot.worldTransform
    val globalVersion: Int get() = sceneRoot.worldVersion
    var instanceId: String = UUID.randomUUID().toString()

    /** The entity that carries this model, living or not, for what hangs on it and talks to it, as a panel does. */
    var carrier: Entity? = null
    private var builtFor: Model? = null
    private var rootNodes: List<SceneObject> = emptyList()
    private var allNodes: List<SceneObject> = emptyList()
    private var nodesByIndex: Map<Int, SceneObject> = emptyMap()
    private var nodeMeshes: Map<SceneObject, List<MeshSurface>> = emptyMap()
    private var observers: Map<SceneObject, NodeObserver> = emptyMap()

    internal val scenePoseNodes: Map<Int, SceneObject> get() = renderScene.instance.poseNodesByIndex
    private var runtimeMaterials = ModelInstanceMaterials(Model.EMPTY)
    private var renderPipeline: ListRenderPipeline? = null
    private var cachedBounds: Bounds3f? = null
    private var keptCullingBounds: Bounds3f? = null
    private var boundsPlacementVersion = 0
    private var posesSinceCullingBounds = 0

    /** Changes with every pose, so what is worked out from one can be kept until the next. */
    var poseVersion = 0
        private set
    private val modelChangeListeners = ArrayList<() -> Unit>()

    val model: Model get() = builtFor ?: Model.EMPTY
    val nodes: List<SceneObject> get() = rootNodes
    val animations: Collection<AnimationClip> get() = model.animations
    val materials: List<Material> get() = runtimeMaterials.values

    /** GPU buffers are created on the render thread, the first time something draws this instance. */
    val pipeline: RenderPipeline
        get() {
            RenderSystem.assertOnRenderThread()
            return renderPipeline ?: ListRenderPipeline().apply(this::collectCommands).also { renderPipeline = it }
        }
    val isFrustumCullingEnabled: Boolean get() = HollowModelManager.metadata(location).frustumCulling

    /** What is authored onto this model's bones. */
    var rig: ModelRig
        get() = currentRig
        set(value) {
            authoredRig = value
            if (sceneRoot.isRemoved) return
            if (currentRig == value) return

            val materialsChanged = currentRig.materials != value.materials
            if (canUpdateRig(currentRig, value)) {
                renderScene.instance.updateRigBoneRestTransforms(currentRig, value)
                currentRig = value
                rigCarriesEffects = value.carriesLegacyEffects()
                renderScene.respecComponents(value, location?.toString().orEmpty())
                if (materialsChanged) dress()
                cachedBounds = null
                keptCullingBounds = null
            } else {
                builtFor?.let(::rebuild)
            }
        }

    private var currentRig: ModelRig = RigAssets.of(location)
    private var authoredRig: ModelRig? = null

    /** What the entity dresses this model in, under what the rig says about each material. */
    private var dressedBy: Map<String, MaterialSource> = emptyMap()

    /** Whether any effect hangs on this model, here or on a model nested in it; effects reach past any box. */
    private var rigCarriesEffects = false
    val carriesEffects: Boolean
        get() = (sceneRoot.scene.context as? ClientSceneContext)?.hasDraws == true || sceneRoot.hasModelEffects() || rigCarriesEffects

    internal fun updatePreviewSystems(
        playSounds: Boolean, effectTime: Float?, effectEmitting: ((String?, String, Float) -> Boolean)?,
    ) {
        val context = renderScene.clientContext ?: return
        context.sounds?.updateAudition(playSounds)
        context.vfx?.updatePreview(effectTime, effectEmitting)
    }

    val triangles get() = model.nodes.sumOf { it.mesh?.primitives?.sumOf { p -> p.positionsCount / 3 } ?: 0 }
    val shapekeys get() = model.nodes.sumOf { it.mesh?.primitives?.sumOf { p -> p.morphTargets.size } ?: 0 }

    init {
        rebuild(flow.value)
    }

    /** Makes sure the instance matches the model that is loaded right now. */
    fun ensureReady() {
        if (sceneRoot.isRemoved) return
        val current = flow.value
        if (builtFor !== current) rebuild(current)
    }

    /** Puts every node back in "T-pose"; the animator then poses on top. */
    fun beginPose() {
        ensureReady()
        for (surfaces in nodeMeshes.values) {
            for (surface in surfaces) surface.setStretchScale(null)
        }
        renderScene.instance.resetPose()
    }

    /** Resolves the imported rig before gameplay constraints can override it. */
    fun applyAuthoredConstraints() = renderScene.instance.applyAuthoredConstraints()

    internal fun applyRigPose() = renderScene.instance.applyRigPose(rig)

    private val scaleMeshes: (SceneObject, Vec3f) -> Unit = { pose, scale ->
        val node = nodesByIndex[pose.poseIndex]
        if (node != null && node.definition.skin == null) {
            nodeMeshes[node]?.forEach { it.setStretchScale(scale) }
        }
    }

    internal fun applyRigConstraints(context: AnimatorEvaluationContext, grounding: RigGroundingState? = null) =
        renderScene.instance.applyRigConstraints(rig, context, grounding, scaleMeshes)

    fun updateGlobalMatrix() {
        sceneRoot.worldTransform
    }

    /** Turns the posed nodes into the matrices the renderer draws from. */
    fun endPose() {
        applyAuthoredConstraints()
        updateGlobalMatrix()
        sceneRoot.poseChildModels(entity, carrier)
        cachedBounds = null
        posesSinceCullingBounds++
        poseVersion++
    }

    internal fun refreshScenePose() {
        renderScene.instance.invalidateConstraints()
        endPose()
    }

    /** Drops the draw commands; they are collected again on the next draw. */
    fun invalidatePipeline() {
        renderPipeline = null
    }

    /** Dresses this instance's materials, by the names the model gave them. */
    fun applyMaterials(overrides: Map<String, MaterialSource>) {
        dressedBy = overrides
        dress()
    }

    private fun dress() {
        runtimeMaterials.apply(dressedBy + currentRig.materials)
        appearanceChanged()
    }

    /** Changes when a node is shown or hidden, components change, or materials are dressed. */
    private var manualAppearanceVersion = 0
    val appearanceVersion: Int get() = manualAppearanceVersion + sceneRoot.branchRevision

    internal fun appearanceChanged() {
        manualAppearanceVersion++
    }

    /** What a pose is written into: this instance's nodes and the clips of its model. */
    fun poseTarget(): PoseTarget = renderScene.instance.poseTarget(rig)

    /** Runs [listener] when newly loaded model replaces older one. */
    fun onModelChange(listener: () -> Unit) {
        modelChangeListeners += listener
    }

    internal fun meshesOf(node: SceneObject): List<MeshSurface> = nodeMeshes[node].orEmpty()

    private fun rebuild(model: Model) {
        val nextRig = authoredRig ?: RigAssets.of(location)
        renderScene.prepare(model, nextRig)
        rebuildContents(model, nextRig)
    }

    private fun rebuildContents(model: Model, nextRig: ModelRig) {
        clearObservers()
        currentRig = nextRig
        rigCarriesEffects = nextRig.carriesLegacyEffects()
        builtFor = model
        runtimeMaterials = ModelInstanceMaterials(model)
        rootNodes = renderScene.preparePoseNodes()
        allNodes = rootNodes.flatMap { it.walkPoseNodes() }
        nodesByIndex = allNodes.associateBy { it.poseIndex }
        val builtMeshes = LinkedHashMap<SceneObject, List<MeshSurface>>()
        val builtObservers = LinkedHashMap<SceneObject, NodeObserver>()
        val canBindMaterialOverride = sceneRoot.accepts(MaterialOverride())
        for (node in allNodes) {
            val bone = nextRig.bone(node.poseName)
            if (bone?.hidden == true) node.setModelVisibility(false)
            val overrideMaterial = bone?.material
            val primitives = node.definition.mesh?.primitives
            if (!primitives.isNullOrEmpty()) {
                builtMeshes[node] = primitives.map { primitive ->
                    val base = runtimeMaterials.resolve(primitive.material)
                    val defaultMaterial =
                        if (overrideMaterial != null && !canBindMaterialOverride) runtimeMaterials.named(
                            overrideMaterial,
                            base
                        )
                        else base
                    MeshSurface(primitive, node, defaultMaterial, ::scenePoseNodes, runtimeMaterials::named)
                }
            }
            val observer = NodeObserver(node)
            node.observe(observer)
            builtObservers[node] = observer
        }
        nodeMeshes = builtMeshes
        observers = builtObservers
        renderScene.bindComponents(
            nextRig,
            location?.toString().orEmpty(),
            ready = location == null || model !== Model.EMPTY
        )
        for (surfaces in nodeMeshes.values) surfaces.forEach { it.material }
        dress()
        invalidatePipeline()
        cachedBounds = null
        keptCullingBounds = null
        modelChangeListeners.forEach { it() }
    }

    private fun clearObservers() {
        for ((node, observer) in observers) node.unobserve(observer)
        observers = emptyMap()
    }

    override fun close() {
        try {
            clearObservers()
        } finally {
            rootNodes = emptyList()
            allNodes = emptyList()
            nodesByIndex = emptyMap()
            nodeMeshes = emptyMap()
            renderPipeline = null
            renderScene.close()
        }
    }

    private fun sceneNodeRemoved(node: SceneObject) {
        observers[node]?.let { node.unobserve(it) }
        observers = observers - node
        nodeMeshes = nodeMeshes - node
        if (rootNodes.any { it === node }) rootNodes = rootNodes.filterNot { it === node }
        if (allNodes.any { it === node }) {
            allNodes = allNodes.filterNot { it === node }
            val index = node.poseIndex
            if (nodesByIndex[index] === node) nodesByIndex = nodesByIndex - index
            renderScene.instance.forgetPose(index, node)
            cachedBounds = null
            keptCullingBounds = null
            invalidatePipeline()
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

    internal val hasWorldSystemUpdates: Boolean
        get() = renderScene.clientContext?.let { it.vfx?.hasDraws == true || it.sounds?.hasActive == true } == true
    internal val readsEffectAnimation: Boolean get() = renderScene.clientContext?.vfx?.needsAnimationVariables == true

    internal fun updateSpatialAudio(modelToWorld: Matrix4dc, entity: Entity, frame: Long) {
        renderScene.clientContext?.sounds?.updateSpatial(modelToWorld, entity, instanceId, frame)
    }

    internal fun updateWorldEffects(modelToWorld: Matrix4dc, camera: Vec3, animation: AnimatorEvaluationContext?) {
        renderScene.clientContext?.vfx?.updateWorld(modelToWorld, camera, animation)
    }

    fun collectCommands(pipeline: RenderPipeline) {
        collectStaticMeshes(pipeline)
        for (node in allNodes) {
            val meshes = nodeMeshes[node].orEmpty()
            meshes.forEach { it.collectCommands(pipeline) }
            for (extrusion in node.meshExtrusions()) {
                extrusion.bind(meshes, ::scenePoseNodes, ::appearanceChanged)
                extrusion.collectCommands(pipeline)
            }
        }
        pipeline.addBatchedRenderable {
            collectSceneNodeDraws(sceneRoot)
            allNodes.forEach { collectSceneNodeDraws(it) }
            sceneRoot.renderChildModels(this)
        }
        val context = renderScene.clientContext
        if (context != null) pipeline.addBatchedRenderable {
            val target = sceneFrame ?: RenderFrames.worldTarget() ?: return@addBatchedRenderable
            context.collect(target, stack.last().pose(), light)
        }
    }

    private fun RenderContext.collectSceneNodeDraws(node: SceneObject) {
        if (!node.isActive || !node.modelVisible) return
        for ((id, component) in node.components) {
            if (!node.componentEnabled(id)) continue
            if (component is ItemSlotAttachmentSpec) renderItemSlot(node, component) { entity }
        }
        for (panel in node.uiPanels()) panel.render(this) { carrier }
    }

    /** Hands the unskinned meshes of this instance to the model's merged geometry, to be drawn as one. */
    private fun collectStaticMeshes(pipeline: RenderPipeline) {
        val geometry = model.staticGeometry ?: return
        val meshes = arrayOfNulls<MeshSurface>(geometry.slots.size)
        val kept = StaticSubmissions(geometry)
        for (node in allNodes) {
            val index = node.poseIndex
            nodeMeshes[node]?.forEach { mesh ->
                if (mesh.primitive.isDynamic) return@forEach
                geometry.slotOf(index, mesh.primitive)?.let { meshes[it.index] = mesh }
            }
        }
        pipeline.addInstancedRenderable { submitStatic(geometry, meshes, kept, poseVersion, appearanceVersion) }
    }

    companion object {
        /** How many poses the culling bounds are kept for before they are worked out again. */
        private const val CULLING_BOUNDS_POSES = 4
    }

    fun child(name: String): SceneObject {
        ensureReady()
        return rootNodes.single { it.poseName == name }
    }

    fun findNode(name: String): SceneObject? {
        ensureReady()
        return allNodes.firstOrNull { it.poseName == name }
    }

    /** Resolves an authored path inside this model instance. */
    fun findNode(path: List<ScenePathSegment>): SceneObject? {
        ensureReady()
        return renderScene.instance.node(path)
    }

    /** The instance's bounds in its own space, recomputed after every pose. */
    fun calculateBounds(): Bounds3f? {
        invalidateBoundsOnPlacementChange()
        return cachedBounds ?: calculateBoundsInternal().also { cachedBounds = it }
    }

    /**
     * The bounds a renderer culls the instance by: [calculateBounds] of a pose a few poses old at most, as a pose
     * moves little from one frame to the next and working them out takes every corner of every mesh.
     */
    fun cullingBounds(): Bounds3f? {
        invalidateBoundsOnPlacementChange()
        keptCullingBounds?.takeIf { posesSinceCullingBounds < CULLING_BOUNDS_POSES }?.let { return it }
        posesSinceCullingBounds = 0
        return calculateBounds().also { keptCullingBounds = it }
    }

    private fun invalidateBoundsOnPlacementChange() {
        val version = globalVersion
        if (boundsPlacementVersion != version) {
            boundsPlacementVersion = version
            cachedBounds = null
            keptCullingBounds = null
        }
    }

    private fun calculateBoundsInternal(): Bounds3f? {
        val builder = BoundsBuilder()
        nodesByIndex.values.forEach { node ->
            val matrix = node.worldTransform
            val margin = node.meshExtrusionMargin()
            node.definition.mesh?.primitives?.forEach { primitive ->
                val localBounds = primitive.localBounds ?: return@forEach
                builder.include(localBounds, matrix, margin)
            }
        }
        return builder.build()
    }
}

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

/** Whether a legacy draw extends beyond the rig's geometry, including nested rigs. */
internal fun ModelRig.carriesLegacyEffects(): Boolean =
    attachments.any(::carriesLegacyEffects) || bones.values.any { it.attachments.any(::carriesLegacyEffects) }

private fun carriesLegacyEffects(spec: Any): Boolean =
    spec is UiPanelAttachmentSpec || spec is ModelAttachmentSpec && spec.rig.carriesLegacyEffects()
