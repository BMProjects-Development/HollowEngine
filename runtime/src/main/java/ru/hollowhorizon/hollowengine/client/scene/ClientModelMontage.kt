package ru.hollowhorizon.hollowengine.client.scene

import ru.hollowhorizon.hollowengine.client.models.internal.animator.ModelAnimator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePriorities
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.models.MontageComponent
import ru.hollowhorizon.hollowengine.common.models.MontageLayerSpec
import ru.hollowhorizon.hollowengine.common.scene.ComponentLifecycle
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import java.util.*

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
        montageAnimator.configureLayers(spec.montages)
        mount?.posePipeline?.markDirty()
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
            previous.posePipeline.unregister(this)
        }
        boundMount = mount
        if (active && mount != null) {
            SceneMontages.bind(this, mount)
            montageAnimator.configureLayers(spec.montages)
            mount.posePipeline.register(this, montageAnimator.asContributor(PosePriorities.MONTAGE))
        } else {
            montageAnimator.configureLayers(emptyList())
        }
    }
}

/**
 * Tracks active [ClientModelMontage] components and binds montage pipeline stages per [ClientModelMount].
 */
@ClientOnly
internal object SceneMontages {
    private val active = Collections.newSetFromMap(IdentityHashMap<ClientModelMontage, Boolean>())
    private val byMount = IdentityHashMap<ClientModelMount, LinkedHashSet<ClientModelMontage>>()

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

    /** Ensures every active [ClientModelMontage] targeting [mount] is registered in [mount]'s [PosePipeline]. */
    fun syncMount(mount: ClientModelMount) {
        if (active.isEmpty()) return
        val root = mount.sceneRoot
        if (root.isRemoved || root.scene.isClosed) return
        val scene = root.scene
        for (candidate in active.toList()) {
            if (candidate.owner.isRemoved || !candidate.owner.isActive || candidate.owner.scene !== scene) continue
            if (!candidate.isTargeting(mount) && candidate.resolveTargetMount() === mount) {
                candidate.bindResolved(mount)
            }
        }
    }

    /** Returns all active [MontageLayerSpec]s targeting [mount] from anywhere in the hierarchy. */
    fun layersFor(mount: ClientModelMount): List<MontageLayerSpec> {
        if (active.isEmpty()) return emptyList()
        syncMount(mount)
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
}

internal fun SceneObject.modelMontageComponent(): ClientModelMontage? {
    for (id in components.keys) {
        if (!componentEnabled(id)) continue
        val lifecycle = componentLifecycle(id) as? ClientModelMontage
        if (lifecycle != null) return lifecycle
    }
    return null
}
