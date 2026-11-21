package ru.hollowhorizon.hollowengine.client.scene

import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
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
 * Owns a [ModelPoseDriver] and registers itself with [SceneAnimators] while active so mounted
 * models under [owner] update directly without centralized loops in `WorldObjectComponents`.
 */
internal class ClientModelAnimator(
    val owner: SceneObject,
    val id: UUID,
    private var spec: AnimatorComponent,
) : ComponentLifecycle {
    private val mountDrivers = IdentityHashMap<ClientModelMount, ModelPoseDriver>()

    private var active = false
    private var fallbackController: Animator? = null

    fun driverFor(mount: ClientModelMount): ModelPoseDriver = mountDrivers.getOrPut(mount) { ModelPoseDriver() }

    override fun activate() {
        active = true
        syncAll()
        SceneAnimators.register(this)
    }

    override fun change(value: Any) {
        val next = value as? AnimatorComponent ?: return
        spec = next
        if (active) syncAll()
    }

    override fun suspend() {
        active = false
        SceneAnimators.unregister(this)
        for (driver in mountDrivers.values) {
            driver.animator.configure(null, null)
            driver.reset()
        }
    }

    override fun remove() {
        active = false
        fallbackController = null
        SceneAnimators.unregister(this)
        for (driver in mountDrivers.values) {
            driver.animator.configure(null, null)
            driver.reset()
        }
        mountDrivers.clear()
    }

    /** Configures [mount]'s driver using [spec.animator] if set, falling back to [fallback] (e.g. model `.hemeta`). */
    fun sync(mount: ClientModelMount, fallback: Animator? = HollowModelManager.animatorOf(mount.location)) {
        fallbackController = fallback
        if (!active) return
        configureDriver(driverFor(mount), fallback)
    }

    /** Configures every tracked driver using [spec.animator] if set, falling back to [fallback] or each mount's asset animator. */
    fun sync(fallback: Animator?) {
        fallbackController = fallback
        if (!active) return
        syncAll()
    }

    private fun syncAll() {
        pruneMountedDrivers()
        for ((mount, driver) in mountDrivers) {
            configureDriver(driver, fallbackController ?: HollowModelManager.animatorOf(mount.location))
        }
    }

    private fun configureDriver(driver: ModelPoseDriver, fallback: Animator?) {
        val explicit =
            spec.animator.takeIf(String::isNotBlank)?.let(ResourceLocation::tryParse)?.let(AnimatorAssets::get)
        driver.animator.configure(explicit ?: fallback, null)
    }

    private fun pruneMountedDrivers() {
        mountDrivers.entries.removeIf { (mount, driver) ->
            val stale = !mount.isMounted
            if (stale) driver.reset()
            stale
        }
    }

    /** Advances all mounted [ClientModelMount]s on [owner] (or [explicitMount] when called directly). */
    fun advance(
        context: AnimatorEvaluationContext,
        frame: Long = TickHandler.renderFrame,
        explicitMount: ClientModelMount? = null,
    ) {
        if (!active || owner.isRemoved || !owner.isActive) return
        pruneMountedDrivers()
        if (explicitMount != null) {
            val driver = driverFor(explicitMount)
            configureDriver(driver, HollowModelManager.animatorOf(explicitMount.location))
            driver.update(explicitMount, context, frame)
            return
        }
        for (binding in owner.components.keys.toList()) {
            if (!owner.componentEnabled(binding)) continue
            val mount = owner.modelMountOf(binding) ?: continue
            val driver = driverFor(mount)
            configureDriver(driver, HollowModelManager.animatorOf(mount.location))
            driver.update(mount, context, frame)
        }
    }
}

/**
 * Self-contained update loop for active [ClientModelAnimator] components in world scenes.
 */
@ClientOnly
internal object SceneAnimators {
    private val active = Collections.newSetFromMap(IdentityHashMap<ClientModelAnimator, Boolean>())
    private val evaluation = AnimatorEvaluationContext()

    fun register(animator: ClientModelAnimator) {
        active.add(animator)
    }

    fun unregister(animator: ClientModelAnimator) {
        active.remove(animator)
    }

    @SubscribeEvent(10)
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
            if (host != null) evaluation.modelToWorld = resolveNodeWorldTransform(host, partialTick)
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
