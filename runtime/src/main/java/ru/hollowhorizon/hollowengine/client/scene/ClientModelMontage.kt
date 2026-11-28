package ru.hollowhorizon.hollowengine.client.scene

import ru.hollowhorizon.hollowengine.client.models.internal.animator.ModelAnimator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePriorities
import ru.hollowhorizon.hollowengine.common.models.MontageComponent
import ru.hollowhorizon.hollowengine.common.models.MontageLayerSpec
import ru.hollowhorizon.hollowengine.common.scene.ComponentLifecycle
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import java.util.UUID

/**
 * Client-side runtime lifecycle for [MontageComponent] on a [SceneObject].
 *
 * Contributes its [MontageLayerSpec]s as a [PosePriorities.MONTAGE] stage in the resolved target
 * [ClientModelMount]'s [PosePipeline], whether an explicit [ClientModelAnimator] is present or not.
 */
internal class ClientModelMontage(
    val owner: SceneObject,
    val id: UUID,
    private var spec: MontageComponent,
) : ComponentLifecycle {
    private val montageAnimator = ModelAnimator()
    private var boundMount: ClientModelMount? = null
    private var active = false
    private val mountBinder = ModelMountBinder { mount ->
        if (!owner.isRemoved && owner.isActive && !isTargeting(mount) && resolveTargetMount() === mount) {
            bindResolved(mount)
        }
    }

    val montages: List<MontageLayerSpec> get() = if (active) spec.montages else emptyList()

    override fun activate() {
        active = true
        ClientModelMount.registerBinder(owner.scene, mountBinder)
        bindMount(resolveTargetMount())
    }

    override fun change(value: Any) {
        val next = value as? MontageComponent ?: return
        spec = next
        if (!active) return
        val mount = resolveTargetMount()
        bindMount(mount)
        montageAnimator.configureLayers(spec.montages)
        mount?.posePipeline?.markDirty()
    }

    override fun suspend() {
        active = false
        ClientModelMount.unregisterBinder(owner.scene, mountBinder)
        bindMount(null)
    }

    override fun remove() {
        active = false
        ClientModelMount.unregisterBinder(owner.scene, mountBinder)
        bindMount(null)
    }

    internal fun resolveTargetMount(): ClientModelMount? = resolveTargetModelMount(owner, spec.target)

    internal fun isTargeting(mount: ClientModelMount): Boolean = active && boundMount === mount && mount.isMounted

    internal fun bindResolved(mount: ClientModelMount) {
        if (active) bindMount(mount)
    }

    internal fun detachFromMount(mount: ClientModelMount) {
        if (boundMount !== mount) return
        mount.detachMontage(this)
        mount.posePipeline.unregister(this)
        boundMount = null
        montageAnimator.configureLayers(emptyList())
    }

    private fun bindMount(mount: ClientModelMount?) {
        val previous = boundMount
        if (previous === mount && (mount == null || mount.isMounted)) return
        if (previous != null) {
            previous.detachMontage(this)
            previous.posePipeline.unregister(this)
        }
        boundMount = mount
        if (active && mount != null) {
            mount.attachMontage(this)
            montageAnimator.configureLayers(spec.montages)
            mount.posePipeline.register(this, montageAnimator.asContributor(PosePriorities.MONTAGE))
        } else {
            montageAnimator.configureLayers(emptyList())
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
