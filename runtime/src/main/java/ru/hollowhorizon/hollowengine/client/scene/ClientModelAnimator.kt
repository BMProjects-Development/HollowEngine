package ru.hollowhorizon.hollowengine.client.scene

import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.ModelAnimator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePriorities
import ru.hollowhorizon.hollowengine.client.models.internal.animator.fillAnimationVariables
import ru.hollowhorizon.hollowengine.client.models.internal.manager.AnimatorAssets
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.common.colliders.resolveNodeWorldTransform
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderLevelStageEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderStage
import ru.hollowhorizon.hollowengine.common.models.Animator
import ru.hollowhorizon.hollowengine.common.models.AnimatorComponent
import ru.hollowhorizon.hollowengine.common.scene.ComponentLifecycle
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import java.util.*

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

    val driver: ModelPoseDriver get() = boundMount?.poseDriver ?: detachedDriver

    override fun activate() {
        active = true
        SceneAnimators.register(this)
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
        SceneAnimators.unregister(this)
        bindMount(null)
    }

    override fun remove() {
        active = false
        fallbackController = null
        SceneAnimators.unregister(this)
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
        unbindPipeline(mount)
        boundMount = null
        detachedDriver.reset()
    }

    private fun bindMount(mount: ClientModelMount?) {
        val current = boundMount
        if (current === mount && (mount == null || mount.isMounted)) return
        if (current != null) {
            SceneAnimators.unbind(this, current)
            unbindPipeline(current)
        }
        boundMount = mount
        if (active && mount != null) {
            SceneAnimators.bind(this, mount)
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
        SceneMontages.syncMount(mount)
        configurePipeline(mount, fallbackController ?: HollowModelManager.animatorOf(mount.location))
        mount.poseDriver.syncOverlayRig(mount, mount.rig)
        mount.poseDriver.update(mount, context, frame)
    }
}

/**
 * Self-contained update loop and target-mount index for active [ClientModelAnimator] components in world scenes.
 */
@ClientOnly
internal object SceneAnimators {
    private val active = Collections.newSetFromMap(IdentityHashMap<ClientModelAnimator, Boolean>())
    private val byMount = IdentityHashMap<ClientModelMount, ClientModelAnimator>()
    private val evaluation = AnimatorEvaluationContext()

    fun register(animator: ClientModelAnimator) {
        active.add(animator)
    }

    fun unregister(animator: ClientModelAnimator) {
        active.remove(animator)
        byMount.entries.removeIf { it.value === animator }
    }

    internal fun bind(animator: ClientModelAnimator, mount: ClientModelMount) {
        val previous = byMount[mount]
        if (previous != null && previous !== animator) {
            previous.detachFromMount(mount)
        }
        byMount[mount] = animator
    }

    internal fun unbind(animator: ClientModelAnimator, mount: ClientModelMount) {
        byMount.remove(mount, animator)
    }

    /** Finds the active [ClientModelAnimator] targeting [mount], regardless of where in the hierarchy it lives. */
    fun animatorFor(mount: ClientModelMount): ClientModelAnimator? {
        byMount[mount]?.let { current ->
            if (current.isDriving(mount)) return current
            byMount.remove(mount, current)
        }
        val root = mount.sceneRoot
        if (root.isRemoved || root.scene.isClosed) return null
        val scene = root.scene
        for (candidate in active.toList()) {
            if (candidate.owner.isRemoved || !candidate.owner.isActive || candidate.owner.scene !== scene) continue
            if (candidate.resolveTargetMount() === mount) {
                candidate.sync(mount)
                return candidate
            }
        }
        return null
    }

    @SubscribeEvent(15)
    fun onUpdateAnimators(event: RenderLevelStageEvent) {
        if (event.stage != RenderStage.AFTER_SKY || active.isEmpty()) return
        val level = Minecraft.getInstance().level ?: return
        val frame = TickHandler.renderFrame
        val partialTick = event.partialTick
        val snapshot = active.toList()
        for (component in snapshot) {
            if (component.owner.isRemoved || !component.owner.isActive) continue
            val host = component.owner.scene.context.capability(Entity::class)
            if (host != null && host.level() !== level) continue
            fillAnimationVariables(evaluation, host, partialTick, level.gameTime)
            evaluation.modelToWorld = host?.let { resolveNodeWorldTransform(it, partialTick) }
            component.advance(evaluation, frame)
        }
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
