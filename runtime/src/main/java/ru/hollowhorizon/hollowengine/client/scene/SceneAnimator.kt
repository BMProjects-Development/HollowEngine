package ru.hollowhorizon.hollowengine.client.scene

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.ModelAnimator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePriorities
import ru.hollowhorizon.hollowengine.client.models.internal.manager.AnimatorAssets
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.common.models.Animator
import ru.hollowhorizon.hollowengine.common.models.AnimatorComponent
import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.*

/** Per-scene registry of active [SceneAnimator] runtimes (both model-backed and plain-hierarchy). */
internal class SceneAnimators : AutoCloseable {
    private val animators = LinkedHashSet<SceneAnimator>()

    val active: Set<SceneAnimator> get() = animators

    fun register(animator: SceneAnimator) {
        animators.add(animator)
    }

    fun unregister(animator: SceneAnimator) {
        animators.remove(animator)
    }

    override fun close() {
        animators.clear()
    }
}

internal val Scene.sceneAnimators: SceneAnimators?
    get() = extensionOrNull()

/**
 * Unified client-side runtime lifecycle for [AnimatorComponent] on any [SceneObject].
 *
 * Drives [PosePipeline] directly on the resolved target [SceneObject] (`spec.target ?: owner`),
 * whether that target hosts a mounted 3D model or is a plain scene/prefab hierarchy.
 */
internal class SceneAnimator(
    val owner: SceneObject,
    val id: UUID,
    private var spec: AnimatorComponent,
) : ComponentLifecycle {
    private val baseAnimator = ModelAnimator()
    private val extraLayersAnimator = ModelAnimator()

    private var boundTarget: SceneObject? = null
    private var boundMount: ClientModelMount? = null
    private var active = false
    private var fallbackController: Animator? = null
    private val mountBinder = ModelMountBinder { mount ->
        if (!owner.isRemoved && owner.isActive && mount.sceneRoot === resolveTargetNode()) {
            sync(mount)
        }
    }

    val driver: ScenePoseDriver get() = (boundTarget ?: owner).poseDriver()

    override fun activate() {
        active = true
        owner.scene.extension(::SceneAnimators).register(this)
        ClientModelMount.registerBinder(owner.scene, mountBinder)
        bindTarget(resolveTargetNode())
    }

    override fun change(value: Any) {
        val next = value as? AnimatorComponent ?: return
        val targetChanged = spec.target != next.target
        spec = next
        if (!active) return
        if (targetChanged) fallbackController = null
        bindTarget(resolveTargetNode())
        configurePipeline(
            boundTarget, fallbackController ?: boundMount?.let { HollowModelManager.animatorOf(it.location) })
    }

    override fun suspend() {
        active = false
        fallbackController = null
        owner.scene.extensionOrNull<SceneAnimators>()?.unregister(this)
        ClientModelMount.unregisterBinder(owner.scene, mountBinder)
        bindTarget(null)
    }

    override fun remove() {
        active = false
        fallbackController = null
        owner.scene.extensionOrNull<SceneAnimators>()?.unregister(this)
        ClientModelMount.unregisterBinder(owner.scene, mountBinder)
        bindTarget(null)
    }

    /** Configures animation stages when [mount] attaches to or reloads on our target node. */
    fun sync(mount: ClientModelMount, fallback: Animator? = HollowModelManager.animatorOf(mount.location)) {
        fallbackController = fallback
        if (!active) return
        bindTarget(mount.sceneRoot)
        configurePipeline(mount.sceneRoot, fallback)
    }

    internal fun resolveTargetNode(): SceneObject? {
        if (owner.isRemoved || owner.scene.isClosed) return null
        val address = spec.target ?: return owner
        val resolved = if (address.instanceId == SceneAddress.SELF) {
            if (address.importedPath.isEmpty()) owner else owner.resolveRelative(address.importedPath)
        } else {
            owner.scene.resolve(address)
        }
        return resolved?.takeUnless { it.isRemoved }
    }

    internal fun isDriving(target: SceneObject): Boolean = active && boundTarget === target && !target.isRemoved

    internal fun isDriving(mount: ClientModelMount): Boolean = active && boundMount === mount && mount.isMounted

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

        if (active && target != null && !target.isRemoved && !target.scene.isClosed) {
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
            spec.animator.takeIf(String::isNotBlank)?.let(ResourceLocation::tryParse)?.let(AnimatorAssets::get)
        baseAnimator.configure(explicit ?: fallback)
        extraLayersAnimator.configureLayers(spec.layers)
        target?.poseDriverOrNull()?.pipeline?.markDirty()
    }

    /** Advances the targeted [SceneObject]'s full [PosePipeline] using [context]. */
    fun advance(
        context: AnimatorEvaluationContext,
        frame: Long = TickHandler.renderFrame,
    ) {
        if (!active || owner.isRemoved || !owner.isActive) return
        val target = preparePipeline() ?: return
        target.poseDriver().update(target, context, frame)
    }
}

internal fun SceneObject.sceneAnimatorComponent(): SceneAnimator? {
    for (id in components.keys) {
        if (!componentEnabled(id)) continue
        val lifecycle = componentLifecycle(id) as? SceneAnimator
        if (lifecycle != null) return lifecycle
    }
    return null
}
