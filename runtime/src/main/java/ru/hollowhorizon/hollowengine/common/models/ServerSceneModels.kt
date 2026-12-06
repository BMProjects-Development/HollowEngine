package ru.hollowhorizon.hollowengine.common.models

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.ModelSceneInstance
import ru.hollowhorizon.hollowengine.client.models.internal.animator.ModelAnimator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePriorities
import ru.hollowhorizon.hollowengine.common.colliders.ServerColliderAssets
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.ComponentLifecycle
import ru.hollowhorizon.hollowengine.common.scene.pose.NodePoseDriver
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.pose.ScenePoseAnimator
import ru.hollowhorizon.hollowengine.common.scene.pose.ScenePoseModel
import ru.hollowhorizon.hollowengine.common.scene.SceneSource
import ru.hollowhorizon.hollowengine.common.scene.hasMountedModel
import ru.hollowhorizon.hollowengine.common.scene.pose.poseDriver
import ru.hollowhorizon.hollowengine.common.scene.pose.poseDriverOrNull
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngine
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngineOrNull
import java.nio.charset.StandardCharsets
import java.util.*

internal fun assetMeshComponentId(primitiveIndex: Int): UUID =
    UUID.nameUUIDFromBytes("hollowengine:asset_mesh:$primitiveIndex".toByteArray(StandardCharsets.UTF_8))

internal fun defaultItemSlotsFor(boneName: String): List<ItemSlot> = when (boneName) {
    "RightHandItem" -> listOf(ItemSlot(slot = RigItemSlot.MAINHAND))
    "LeftHandItem" -> listOf(ItemSlot(slot = RigItemSlot.OFFHAND))
    else -> emptyList()
}

/**
 * Server-side lifecycle for [ModelArmature]: binds prefab-imported bone nodes to the shared binary [Model] asset and
 * registers this model directly into the scene's [ru.hollowhorizon.hollowengine.common.scene.pose.ScenePoseEngine].
 */
internal class ServerModelArmature(
    private val owner: SceneObject,
    @Suppress("unused")
    private val id: UUID,
    private var spec: ModelArmature,
) : ComponentLifecycle, ScenePoseModel {
    private var active = false
    private var removed = false
    private var instance: ModelSceneInstance? = null

    override val root: SceneObject get() = owner

    override val isMounted: Boolean get() = active && !removed && !owner.isRemoved && !owner.scene.isClosed

    internal val modelLocation: String get() = spec.model

    internal val sceneInstance: ModelSceneInstance?
        get() = instance?.takeUnless { it.root.isRemoved }

    override fun activate() {
        active = true
        track(this)
        if (!removed && !owner.isRemoved && !owner.scene.isClosed) {
            owner.scene.poseEngine.registerModel(this)
            owner.scene.defer(::mount)
        }
    }

    override fun change(value: Any) {
        val next = value as? ModelArmature ?: return
        if (next.model == spec.model) return
        spec = next
        if (active && !removed && !owner.isRemoved && !owner.scene.isClosed) {
            owner.scene.defer(::mount)
        }
    }

    override fun suspend() {
        active = false
        owner.scene.poseEngineOrNull?.unregisterModel(this)
    }

    override fun remove() {
        active = false
        removed = true
        owner.scene.poseEngineOrNull?.unregisterModel(this)
        untrack(this)
        instance = null
        owner.hasMountedModel = false
    }

    override fun prepareInstance(): ModelSceneInstance? = ensureMounted()

    override fun prepareDefaultAnimator(driver: NodePoseDriver) {
        driver.animator.configure(ServerColliderAssets.animatorOf(spec.model))
    }

    override fun onSettledTransformChanged() {
        sceneInstance?.let {
            it.invalidateConstraints()
            it.applyAuthoredConstraints()
        }
    }

    internal fun ensureMounted(): ModelSceneInstance? {
        sceneInstance?.let { return it }
        mount()
        return sceneInstance
    }

    private fun mount() {
        if (!active || removed || owner.isRemoved || owner.scene.isClosed) return
        if (spec.model.isNotBlank() && owner.physicalParent?.hasSourceCycle(SceneSource(spec.model)) == true) {
            HollowEngine.LOGGER.warn("Skipping recursive model armature '{}' under '{}'", spec.model, owner.name)
            return
        }
        val asset = ServerSceneModels.resolveModel(spec.model)
        if (asset == null) {
            HollowEngine.LOGGER.warn("Could not load model '{}' for server scene node '{}'", spec.model, owner.name)
            return
        }
        val existing = instance?.takeUnless { it.root.isRemoved }
        if (existing != null) {
            existing.reload(asset)
        } else {
            instance = ModelSceneInstance.mount(owner, asset)
        }
        owner.hasMountedModel = true
    }

    companion object {
        private val live = WeakHashMap<ServerModelArmature, Boolean>()
        private val byRoot = IdentityHashMap<SceneObject, ServerModelArmature>()

        private fun track(armature: ServerModelArmature) {
            synchronized(live) {
                live[armature] = true
                byRoot[armature.owner] = armature
            }
        }

        private fun untrack(armature: ServerModelArmature) {
            synchronized(live) {
                live.remove(armature)
                if (byRoot[armature.owner] === armature) byRoot.remove(armature.owner)
            }
        }

        internal fun ofRoot(root: SceneObject): ServerModelArmature? = synchronized(live) { byRoot[root] }

        internal fun syncAll() {
            val entries = synchronized(live) { live.keys.toList() }
            for (armature in entries) {
                if (armature.active && !armature.removed) armature.mount()
            }
        }
    }
}

/**
 * Server-side lifecycle for [AnimatorComponent]: registers itself in [ScenePoseEngine] and binds its base/extra
 * animation layers directly onto the resolved target node's [NodePoseDriver].
 */
internal class ServerSceneAnimator(
    override val owner: SceneObject,
    @Suppress("unused")
    private val id: UUID,
    private var spec: AnimatorComponent,
) : ComponentLifecycle, ScenePoseAnimator {
    private val baseAnimator = ModelAnimator()
    private val extraLayersAnimator = ModelAnimator()
    private var boundTarget: SceneObject? = null
    private var active = false

    override fun activate() {
        active = true
        owner.scene.poseEngine.registerAnimator(this)
        bindAndConfigure(resolveTargetNode())
    }

    override fun change(value: Any) {
        val next = value as? AnimatorComponent ?: return
        spec = next
        if (!active) return
        bindAndConfigure(resolveTargetNode())
    }

    override fun suspend() {
        active = false
        owner.scene.poseEngineOrNull?.unregisterAnimator(this)
        bindAndConfigure(null)
    }

    override fun remove() {
        active = false
        owner.scene.poseEngineOrNull?.unregisterAnimator(this)
        bindAndConfigure(null)
    }

    override fun resolveTargetNode(): SceneObject? = spec.resolveTarget(owner)

    override fun prepareForPose(): SceneObject? {
        if (!active) return null
        val target = resolveTargetNode()
        bindAndConfigure(target)
        return target
    }

    private fun bindAndConfigure(target: SceneObject?) {
        val previous = boundTarget
        if (previous != null && previous !== target && !previous.isRemoved && !previous.scene.isClosed) {
            unbind(previous)
        }
        boundTarget = target
        if (!active || target == null || target.isRemoved || target.scene.isClosed) {
            baseAnimator.configure(null)
            extraLayersAnimator.configureLayers(emptyList())
            return
        }
        val driver = target.poseDriver()
        if (previous !== target) {
            driver.animator.configure(null)
            driver.reset()
            driver.pipeline.register(baseAnimator, baseAnimator.asContributor(PosePriorities.ANIMATOR))
            driver.pipeline.register(
                extraLayersAnimator,
                extraLayersAnimator.asContributor(PosePriorities.EXTRA_LAYERS)
            )
        }
        val explicit = spec.animator.takeIf(String::isNotBlank)?.let(ResourceLocation::tryParse)
            ?.let(ServerColliderAssets::animatorById)
        val fallback = ServerModelArmature.ofRoot(target)?.let { ServerColliderAssets.animatorOf(it.modelLocation) }
        baseAnimator.configure(explicit ?: fallback)
        extraLayersAnimator.configureLayers(spec.layers)
        driver.pipeline.markDirty()
    }

    private fun unbind(target: SceneObject) {
        val driver = target.poseDriverOrNull() ?: return
        driver.pipeline.unregister(baseAnimator)
        driver.pipeline.unregister(extraLayersAnimator)
        driver.reset()
    }
}

/** Resolves server-side binary model metadata without client render allocations. */
internal object ServerSceneModels {
    internal fun resolveModel(location: String): Model? {
        if (location.isBlank()) return Model.EMPTY
        val parsed = ResourceLocation.tryParse(location) ?: return ServerModelAnimationMetadata.model(location)
        return ModelPrefabImporter.resolveModel(parsed, LogicalSide.SERVER)
    }
}
