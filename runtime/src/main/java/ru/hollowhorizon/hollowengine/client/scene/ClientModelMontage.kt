package ru.hollowhorizon.hollowengine.client.scene

import net.minecraft.client.Minecraft
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.composeAnimator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.fillAnimationVariables
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.common.colliders.resolveNodeWorldTransform
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderLevelStageEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderStage
import ru.hollowhorizon.hollowengine.common.models.MontageComponent
import ru.hollowhorizon.hollowengine.common.models.MontageLayerSpec
import ru.hollowhorizon.hollowengine.common.scene.ComponentLifecycle
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import java.util.*

/**
 * Client-side runtime lifecycle for [MontageComponent] on a [SceneObject].
 *
 * Contributes its [MontageLayerSpec]s to the resolved target [ClientModelMount]'s animator (if any),
 * or drives the target mount directly via [driver] when no [ClientModelAnimator] owns it.
 */
internal class ClientModelMontage(
    val owner: SceneObject,
    val id: UUID,
    private var spec: MontageComponent,
) : ComponentLifecycle {
    val driver: ModelPoseDriver = ModelPoseDriver()

    private var boundMount: ClientModelMount? = null
    private var active = false

    val montages: List<MontageLayerSpec> get() = if (active) spec.montages else emptyList()

    override fun activate() {
        active = true
        SceneMontages.register(this)
        bindMount(resolveTargetMount())
    }

    override fun change(value: Any) {
        val next = value as? MontageComponent ?: return
        spec = next
        if (!active) return
        val mount = resolveTargetMount()
        bindMount(mount)
        mount?.let { SceneAnimators.animatorFor(it)?.refresh() }
    }

    override fun suspend() {
        active = false
        SceneMontages.unregister(this)
        bindMount(null)
    }

    override fun remove() {
        active = false
        SceneMontages.unregister(this)
        bindMount(null)
    }

    internal fun resolveTargetMount(): ClientModelMount? = resolveTargetModelMount(owner, spec.target)

    internal fun isTargeting(mount: ClientModelMount): Boolean = active && boundMount === mount && mount.isMounted

    internal fun bindResolved(mount: ClientModelMount) {
        if (active) bindMount(mount)
    }

    private fun bindMount(mount: ClientModelMount?) {
        val previous = boundMount
        if (previous === mount && (mount == null || mount.isMounted)) return
        if (previous != null) {
            SceneMontages.unbind(this, previous)
            driver.animator.configure(null)
            driver.reset()
            SceneAnimators.animatorFor(previous)?.refresh()
        }
        boundMount = mount
        if (active && mount != null) {
            SceneMontages.bind(this, mount)
            SceneAnimators.animatorFor(mount)?.refresh()
        }
    }

    /** Advances the targeted [ClientModelMount] when no [ClientModelAnimator] is driving it. */
    fun advance(
        context: AnimatorEvaluationContext,
        frame: Long = TickHandler.renderFrame,
    ) {
        if (!active || owner.isRemoved || !owner.isActive || spec.montages.isEmpty()) return
        val mount = resolveTargetMount()
        bindMount(mount)
        if (mount == null || SceneAnimators.animatorFor(mount) != null) return
        val layers = SceneMontages.layersFor(mount)
        if (layers.isEmpty()) return
        driver.animator.configure(composeAnimator(HollowModelManager.animatorOf(mount.location), layers))
        driver.update(mount, context, frame)
    }
}

/**
 * Tracks active [ClientModelMontage] components and exposes active montage layers per [ClientModelMount].
 */
@ClientOnly
internal object SceneMontages {
    private val active = Collections.newSetFromMap(IdentityHashMap<ClientModelMontage, Boolean>())
    private val byMount = IdentityHashMap<ClientModelMount, LinkedHashSet<ClientModelMontage>>()
    private val evaluation = AnimatorEvaluationContext()

    fun register(montage: ClientModelMontage) {
        active.add(montage)
    }

    fun unregister(montage: ClientModelMontage) {
        active.remove(montage)
        val iterator = byMount.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            entry.value.remove(montage)
            if (entry.value.isEmpty()) iterator.remove()
        }
    }

    internal fun bind(montage: ClientModelMontage, mount: ClientModelMount) {
        byMount.getOrPut(mount) { LinkedHashSet() }.add(montage)
    }

    internal fun unbind(montage: ClientModelMontage, mount: ClientModelMount) {
        val set = byMount[mount] ?: return
        set.remove(montage)
        if (set.isEmpty()) byMount.remove(mount)
    }

    /** Returns all active [MontageLayerSpec]s targeting [mount] from anywhere in the hierarchy. */
    fun layersFor(mount: ClientModelMount): List<MontageLayerSpec> {
        if (active.isEmpty()) return emptyList()
        val root = mount.sceneRoot
        if (root.isRemoved || root.scene.isClosed) return emptyList()
        val scene = root.scene
        for (candidate in active.toList()) {
            if (candidate.owner.isRemoved || !candidate.owner.isActive || candidate.owner.scene !== scene) continue
            if (!candidate.isTargeting(mount) && candidate.resolveTargetMount() === mount) {
                candidate.bindResolved(mount)
            }
        }
        val bound = byMount[mount] ?: return emptyList()
        val result = ArrayList<MontageLayerSpec>()
        val iterator = bound.iterator()
        while (iterator.hasNext()) {
            val component = iterator.next()
            if (!component.isTargeting(mount)) {
                iterator.remove()
                continue
            }
            result.addAll(component.montages)
        }
        if (bound.isEmpty()) byMount.remove(mount)
        return result
    }

    @SubscribeEvent(14)
    fun onUpdateMontages(event: RenderLevelStageEvent) {
        if (event.stage != RenderStage.AFTER_SKY || active.isEmpty()) return
        val level = Minecraft.getInstance().level ?: return
        val frame = TickHandler.renderFrame
        val partialTick = event.partialTick
        val driven = Collections.newSetFromMap(IdentityHashMap<ClientModelMount, Boolean>())
        for (component in active.toList()) {
            if (component.owner.isRemoved || !component.owner.isActive || component.montages.isEmpty()) continue
            val host = component.owner.scene.context.capability(Entity::class)
            if (host != null && host.level() !== level) continue
            val mount = component.resolveTargetMount() ?: continue
            if (SceneAnimators.animatorFor(mount) != null || !driven.add(mount)) continue
            fillAnimationVariables(evaluation, host, partialTick, level.gameTime)
            evaluation.modelToWorld = host?.let { resolveNodeWorldTransform(it, partialTick) }
            component.advance(evaluation, frame)
        }
    }
}

internal fun SceneObject.modelMontageComponent(): ClientModelMontage? {
    for (id in components.keys) {
        if (!componentEnabled(id)) continue
        val lifecycle = componentLifecycle(id) as? ClientModelMontage
        if (lifecycle != null) return lifecycle
    }
    return null
}
