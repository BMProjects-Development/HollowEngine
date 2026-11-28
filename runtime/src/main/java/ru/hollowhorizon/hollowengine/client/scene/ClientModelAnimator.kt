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
import ru.hollowhorizon.hollowengine.common.scene.ComponentLifecycle
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import java.util.UUID

/**
 * Client-side runtime lifecycle for [AnimatorComponent] on a [SceneObject].
 *
 * May live anywhere in a [Scene]; contributes base animator and per-entity layer stages into the target
 * [ClientModelMount]'s [PosePipeline] (`spec.target` or [owner] when `target` is null).
 */
internal class ClientModelAnimator(
    val owner: SceneObject,
    val id: UUID,
    private var spec: AnimatorComponent,
) : ComponentLifecycle {
    private val baseAnimator = ModelAnimator()
    private val extraLayersAnimator = ModelAnimator()
    private val detachedDriver = ModelPoseDriver()

    private var boundMount: ClientModelMount? = null
    private var active = false
    private var fallbackController: Animator? = null
    private val mountBinder = ModelMountBinder { mount ->
        if (!owner.isRemoved && owner.isActive && !isDriving(mount) && resolveTargetMount() === mount) {
            sync(mount)
        }
    }

    val driver: ModelPoseDriver get() = boundMount?.poseDriver ?: detachedDriver

    override fun activate() {
        active = true
        ClientModelMount.registerBinder(owner.scene, mountBinder)
        bindMount(resolveTargetMount())
    }

    override fun change(value: Any) {
        val next = value as? AnimatorComponent ?: return
        val targetChanged = spec.target != next.target
        spec = next
        if (!active) return
        if (targetChanged) fallbackController = null
        val mount = resolveTargetMount()
        bindMount(mount)
        if (mount != null) configurePipeline(mount, fallbackController ?: HollowModelManager.animatorOf(mount.location))
    }

    override fun suspend() {
        active = false
        fallbackController = null
        ClientModelMount.unregisterBinder(owner.scene, mountBinder)
        bindMount(null)
    }

    override fun remove() {
        active = false
        fallbackController = null
        ClientModelMount.unregisterBinder(owner.scene, mountBinder)
        bindMount(null)
    }

    /** Configures animation stages for [mount] using [spec.animator] if set, falling back to [fallback] (e.g. model `.hemeta`). */
    fun sync(mount: ClientModelMount, fallback: Animator? = HollowModelManager.animatorOf(mount.location)) {
        fallbackController = fallback
        if (!active) return
        bindMount(mount)
        configurePipeline(mount, fallback)
    }

    /** Resolves the single target [ClientModelMount] addressed by [spec.target], or on [owner] when null. */
    internal fun resolveTargetMount(): ClientModelMount? = resolveTargetModelMount(owner, spec.target)

    internal fun isDriving(mount: ClientModelMount): Boolean = active && boundMount === mount && mount.isMounted

    internal fun detachFromMount(mount: ClientModelMount) {
        if (boundMount !== mount) return
        fallbackController = null
        mount.detachAnimator(this)
        unbindPipeline(mount)
        boundMount = null
        detachedDriver.reset()
    }

    internal fun preparePipeline(mount: ClientModelMount) {
        mount.syncBindings()
        configurePipeline(mount, fallbackController ?: HollowModelManager.animatorOf(mount.location))
    }

    private fun bindMount(mount: ClientModelMount?) {
        val current = boundMount
        if (current === mount && (mount == null || mount.isMounted)) return
        if (current != null) {
            current.detachAnimator(this)
            unbindPipeline(current)
        }
        boundMount = mount
        if (active && mount != null) {
            mount.attachAnimator(this)
            mount.poseDriver.animator.configure(null)
            mount.poseDriver.reset()
            mount.posePipeline.register(baseAnimator, baseAnimator.asContributor(PosePriorities.ANIMATOR))
            mount.posePipeline.register(extraLayersAnimator, extraLayersAnimator.asContributor(PosePriorities.EXTRA_LAYERS))
            configurePipeline(mount, fallbackController ?: HollowModelManager.animatorOf(mount.location))
        } else {
            baseAnimator.configure(null)
            extraLayersAnimator.configureLayers(emptyList())
            detachedDriver.reset()
        }
    }

    private fun unbindPipeline(mount: ClientModelMount) {
        mount.posePipeline.unregister(baseAnimator)
        mount.posePipeline.unregister(extraLayersAnimator)
        mount.poseDriver.reset()
        baseAnimator.configure(null)
        extraLayersAnimator.configureLayers(emptyList())
    }

    private fun configurePipeline(mount: ClientModelMount, fallback: Animator?) {
        val explicit =
            spec.animator.takeIf(String::isNotBlank)?.let(ResourceLocation::tryParse)?.let(AnimatorAssets::get)
        baseAnimator.configure(explicit ?: fallback)
        extraLayersAnimator.configureLayers(spec.layers)
        mount.posePipeline.markDirty()
    }

    /** Advances the targeted [ClientModelMount]'s full [PosePipeline] using [context]. */
    fun advance(
        context: AnimatorEvaluationContext,
        frame: Long = TickHandler.renderFrame,
    ) {
        if (!active || owner.isRemoved || !owner.isActive) return
        val mount = resolveTargetMount()
        bindMount(mount)
        if (mount == null) return
        preparePipeline(mount)
        mount.poseDriver.update(mount, context, frame)
    }
}

internal fun SceneObject.modelAnimatorComponent(): ClientModelAnimator? {
    for (id in components.keys) {
        if (!componentEnabled(id)) continue
        val lifecycle = componentLifecycle(id) as? ClientModelAnimator
        if (lifecycle != null) return lifecycle
    }
    return null
}
