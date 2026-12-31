package ru.hollowhorizon.hollowengine.common.models

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.ModelSceneInstance
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.v2.RigGroundingState
import ru.hollowhorizon.hollowengine.client.models.internal.animator.ModelAnimator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePriorities
import ru.hollowhorizon.hollowengine.client.models.internal.manager.AnimatorAssets
import ru.hollowhorizon.hollowengine.common.colliders.ServerColliderAssets
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.SceneSource
import ru.hollowhorizon.hollowengine.common.scene.extension
import ru.hollowhorizon.hollowengine.common.scene.extensionOrNull
import ru.hollowhorizon.hollowengine.common.scene.hasMountedModel
import ru.hollowhorizon.hollowengine.common.scene.pose.*
import java.nio.charset.StandardCharsets
import java.util.*

internal fun assetMeshComponentId(primitiveIndex: Int): UUID =
    UUID.nameUUIDFromBytes("hollowengine:asset_mesh:$primitiveIndex".toByteArray(StandardCharsets.UTF_8))

/**
 * Server-side [ModelArmature] implementation: binds prefab-imported bone nodes to the shared binary [Model] asset and
 * registers this model directly into the scene's [ru.hollowhorizon.hollowengine.common.scene.pose.ScenePoseEngine].
 */
internal class ServerModelArmature : ModelArmature(), ScenePoseModel {
    private val ik = RigGroundingState(plantFeet = false)
    private var removed = false
    private var instance: ModelSceneInstance? = null

    override val root: SceneObject get() = owner as SceneObject

    override val isMounted: Boolean get() = isActive && !removed && !root.isRemoved && !scene.isClosed

    internal val modelLocation: String get() = model

    internal val sceneInstance: ModelSceneInstance?
        get() = instance?.takeUnless { it.root.isRemoved }

    override fun onEnable() {
        track(this)
        if (!removed && !root.isRemoved && !scene.isClosed) {
            scene.poseEngine.registerModel(this)
            scene.defer(::mount)
        }
    }

    override fun onChanged(paths: Set<SchemaPath>) {
        if (isActive && !removed && !root.isRemoved && !scene.isClosed) {
            scene.defer(::mount)
        }
    }

    override fun onDisable() {
        scene.poseEngineOrNull?.unregisterModel(this)
    }

    override fun onDestroy() {
        removed = true
        scene.poseEngineOrNull?.unregisterModel(this)
        untrack(this)
        instance = null
        root.hasMountedModel = false
    }

    override fun prepareInstance(): ModelSceneInstance? = ensureMounted()

    override fun applyRigConstraints(instance: ModelSceneInstance, context: AnimatorEvaluationContext) {
        instance.applyRigConstraints(context, ik)
    }

    override fun prepareDefaultAnimator(driver: NodePoseDriver) {
        driver.animator.configure(ServerColliderAssets.animatorOf(model))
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
        if (!isActive || removed || root.isRemoved || scene.isClosed) return
        if (model.isNotBlank() && root.physicalParent?.hasSourceCycle(SceneSource(model)) == true) {
            HollowEngine.LOGGER.warn("Skipping recursive model armature '{}' under '{}'", model, root.name)
            return
        }
        val asset = ServerSceneModels.resolveModel(model)
        if (asset == null) {
            HollowEngine.LOGGER.warn("Could not load model '{}' for server scene node '{}'", model, root.name)
            return
        }
        val existing = instance?.takeUnless { it.root.isRemoved }
        if (existing != null) {
            existing.reload(asset)
        } else {
            instance = ModelSceneInstance.mount(root, asset)
        }
        root.hasMountedModel = true
    }

    companion object {
        private val live = WeakHashMap<ServerModelArmature, Boolean>()
        private val byRoot = IdentityHashMap<SceneObject, ServerModelArmature>()

        private fun track(armature: ServerModelArmature) {
            synchronized(live) {
                live[armature] = true
                byRoot[armature.root] = armature
            }
        }

        private fun untrack(armature: ServerModelArmature) {
            synchronized(live) {
                live.remove(armature)
                if (byRoot[armature.root] === armature) byRoot.remove(armature.root)
            }
        }

        internal fun ofRoot(root: SceneObject): ServerModelArmature? = synchronized(live) { byRoot[root] }

        internal fun syncAll() {
            val entries = synchronized(live) { live.keys.toList() }
            for (armature in entries) {
                if (armature.isActive && !armature.removed) armature.mount()
            }
        }
    }
}

/**
 * Server-side [AnimatorComponent] implementation: registers itself in [ScenePoseEngine] and binds its base/extra
 * animation layers directly onto the resolved target node's [NodePoseDriver].
 */
internal class ServerSceneAnimator : AnimatorComponent(), ScenePoseAnimator {
    private class Instances : LinkedHashSet<ServerSceneAnimator>()

    override fun onAwake() {
        scene.extension(::Instances).add(this)
    }

    override fun onDestroy() {
        scene.extensionOrNull<Instances>()?.remove(this)
    }

    companion object {
        fun expireLayers(scene: Scene, now: Long) {
            val animators = scene.extensionOrNull<Instances>() ?: return
            fun expired(layer: AnimatorLayerSpec) =
                layer is ClipAnimationLayerSpec && layer.removeAtGameTime?.let { it <= now } == true

            if (animators.none { it.layers.any(::expired) }) return
            for (animator in animators.toList()) {
                if (animator in animators && animator.layers.any(::expired)) {
                    animator.layers = animator.layers.filterNot(::expired)
                }
            }
        }
    }

    private val baseAnimator = ModelAnimator()
    private val extraLayersAnimator = ModelAnimator()
    private var boundTarget: SceneObject? = null

    override val ownerNode: SceneObject get() = owner as SceneObject

    override fun onEnable() {
        scene.poseEngine.registerAnimator(this)
        bindAndConfigure(resolveTargetNode())
    }

    override fun onChanged(paths: Set<SchemaPath>) {
        if (!isActive) return
        bindAndConfigure(resolveTargetNode())
    }

    override fun onDisable() {
        scene.poseEngineOrNull?.unregisterAnimator(this)
        bindAndConfigure(null)
    }

    override fun resolveTargetNode(): SceneObject? = resolveTarget(ownerNode)

    override fun prepareForPose(): SceneObject? {
        if (!isActive) return null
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
        if (!isActive || target == null || target.isRemoved || target.scene.isClosed) {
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
        val explicit = animator.takeIf(String::isNotBlank)?.let(ResourceLocation::tryParse)
            ?.let { AnimatorAssets.get(it, LogicalSide.SERVER) }
        val fallback = ServerModelArmature.ofRoot(target)?.let { ServerColliderAssets.animatorOf(it.modelLocation) }
        baseAnimator.configure(explicit ?: fallback)
        extraLayersAnimator.configureLayers(layers)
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
