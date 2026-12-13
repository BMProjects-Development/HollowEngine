package ru.hollowhorizon.hollowengine.client.scene

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.ModelAnimator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePriorities
import ru.hollowhorizon.hollowengine.client.models.internal.manager.AnimatorAssets
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.common.models.Animator
import ru.hollowhorizon.hollowengine.common.models.AnimatorComponent
import ru.hollowhorizon.hollowengine.common.models.resolveTarget
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.NodePoseDriver
import ru.hollowhorizon.hollowengine.common.scene.pose.ScenePoseAnimator
import ru.hollowhorizon.hollowengine.common.scene.pose.poseDriver
import ru.hollowhorizon.hollowengine.common.scene.pose.poseDriverOrNull
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngine
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngineOrNull

/**
 * Unified client-side implementation of [AnimatorComponent] on any [SceneObject].
 *
 * Registers itself directly in [ru.hollowhorizon.hollowengine.common.scene.pose.ScenePoseEngine] and drives [PosePipeline] on the resolved target
 * [SceneObject] (`target ?: ownerNode`), whether that target hosts a mounted 3D model or is a plain hierarchy.
 */
internal class SceneAnimator : AnimatorComponent(), ScenePoseAnimator {
    private val baseAnimator = ModelAnimator()
    private val extraLayersAnimator = ModelAnimator()

    private var boundTarget: SceneObject? = null
    private var boundMount: ClientModelMount? = null
    private var fallbackController: Animator? = null
    private val mountBinder = ModelMountBinder { mount ->
        if (!ownerNode.isRemoved && ownerNode.isActive && mount.sceneRoot === resolveTargetNode()) {
            sync(mount)
        }
    }

    override val ownerNode: SceneObject get() = owner as SceneObject

    val driver: NodePoseDriver get() = (boundTarget ?: ownerNode).poseDriver()

    override fun onEnable() {
        scene.poseEngine.registerAnimator(this)
        ClientModelMount.registerBinder(scene, mountBinder)
        bindTarget(resolveTargetNode())
    }

    override fun onChanged(paths: Set<SchemaPath>) {
        if (!isActive) return
        if (paths.any { it.rootField?.name == "target" }) fallbackController = null
        bindTarget(resolveTargetNode())
        configurePipeline(
            boundTarget, fallbackController ?: boundMount?.let { HollowModelManager.animatorOf(it.location) })
    }

    override fun onDisable() {
        fallbackController = null
        scene.poseEngineOrNull?.unregisterAnimator(this)
        ClientModelMount.unregisterBinder(scene, mountBinder)
        bindTarget(null)
    }

    /** Configures animation stages when [mount] attaches to or reloads on our target node. */
    fun sync(mount: ClientModelMount, fallback: Animator? = HollowModelManager.animatorOf(mount.location)) {
        fallbackController = fallback
        if (!isActive) return
        bindTarget(mount.sceneRoot)
        configurePipeline(mount.sceneRoot, fallback)
    }

    override fun resolveTargetNode(): SceneObject? = resolveTarget(ownerNode)

    override fun prepareForPose(): SceneObject? = preparePipeline()

    internal fun isDriving(target: SceneObject): Boolean = isActive && boundTarget === target && !target.isRemoved

    internal fun isDriving(mount: ClientModelMount): Boolean = isActive && boundMount === mount && mount.isMounted

    internal fun detachFromMount(mount: ClientModelMount) {
        if (boundMount !== mount) return
        mount.detachAnimator(this)
        boundMount = null
        fallbackController = null
        configurePipeline(boundTarget, null)
    }

    internal fun preparePipeline(mount: ClientModelMount) {
        mount.syncBindings()
        bindTarget(mount.sceneRoot)
        configurePipeline(mount.sceneRoot, fallbackController ?: HollowModelManager.animatorOf(mount.location))
    }

    internal fun preparePipeline(): SceneObject? {
        val target = resolveTargetNode() ?: return null
        bindTarget(target)
        val mount = ClientModelMount.ofRoot(target)?.takeIf { it.isMounted }
        configurePipeline(target, fallbackController ?: mount?.let { HollowModelManager.animatorOf(it.location) })
        return target
    }

    private fun bindTarget(target: SceneObject?) {
        val previousTarget = boundTarget
        val nextMount = target?.let(ClientModelMount::ofRoot)?.takeIf { it.isMounted }
        val previousMount = boundMount

        if (previousTarget === target && previousMount === nextMount) return

        if (previousMount != null && previousMount !== nextMount) {
            previousMount.detachAnimator(this)
        }
        if (previousTarget != null && previousTarget !== target && !previousTarget.isRemoved && !previousTarget.scene.isClosed) {
            unbindPipeline(previousTarget)
        }

        boundTarget = target
        boundMount = nextMount

        if (isActive && target != null && !target.isRemoved && !target.scene.isClosed) {
            if (nextMount != null && nextMount !== previousMount) {
                nextMount.attachAnimator(this)
            }
            if (previousTarget !== target) {
                val targetDriver = target.poseDriver()
                targetDriver.animator.configure(null)
                targetDriver.reset()
                targetDriver.pipeline.register(baseAnimator, baseAnimator.asContributor(PosePriorities.ANIMATOR))
                targetDriver.pipeline.register(
                    extraLayersAnimator, extraLayersAnimator.asContributor(PosePriorities.EXTRA_LAYERS)
                )
            }
            configurePipeline(
                target, fallbackController ?: nextMount?.let { HollowModelManager.animatorOf(it.location) })
        } else {
            baseAnimator.configure(null)
            extraLayersAnimator.configureLayers(emptyList())
        }
    }

    private fun unbindPipeline(target: SceneObject) {
        val targetDriver = target.poseDriverOrNull() ?: return
        targetDriver.pipeline.unregister(baseAnimator)
        targetDriver.pipeline.unregister(extraLayersAnimator)
        targetDriver.reset()
        baseAnimator.configure(null)
        extraLayersAnimator.configureLayers(emptyList())
    }

    private fun configurePipeline(target: SceneObject?, fallback: Animator?) {
        val explicit =
            animator.takeIf(String::isNotBlank)?.let(ResourceLocation::tryParse)?.let(AnimatorAssets::get)
        baseAnimator.configure(explicit ?: fallback)
        extraLayersAnimator.configureLayers(layers)
        target?.poseDriverOrNull()?.pipeline?.markDirty()
    }

    /** Advances the targeted [SceneObject]'s full [PosePipeline] using [context]. */
    fun advance(
        context: AnimatorEvaluationContext,
        frame: Long = TickHandler.renderFrame,
    ) {
        if (!isActive || ownerNode.isRemoved || !ownerNode.isActive) return
        val target = preparePipeline() ?: return
        target.poseDriver().update(target, context, frame)
    }
}

internal fun SceneObject.sceneAnimatorComponent(): SceneAnimator? =
    componentsOfType<SceneAnimator>().firstOrNull { it.isActive }
