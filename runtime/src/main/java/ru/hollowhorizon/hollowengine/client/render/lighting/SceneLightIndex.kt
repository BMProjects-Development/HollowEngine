package ru.hollowhorizon.hollowengine.client.render.lighting

import org.joml.FrustumIntersection
import org.joml.Vector3dc
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.render.spatial.SpatialIndex
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*

internal val Scene.hasLightSources: Boolean
    get() = activeBindings(PointLight::class).isNotEmpty() || activeBindings(SpotLight::class).isNotEmpty() ||
        vfxEffects?.hasParticleLights == true

/** The collector performs the final sphere test, including lights centered outside the frustum. */
internal fun Scene.forEachVisibleLight(
    space: SceneWorldSpace,
    eye: Vector3dc,
    frustum: FrustumIntersection,
    scope: LocalSceneScope?,
    scratch: LightSample,
    visit: (LightSample) -> Unit,
) {
    if (isClosed || context.side != LogicalSide.CLIENT) return
    val points = activeBindings(PointLight::class)
    val spots = activeBindings(SpotLight::class)
    if (points.size + spots.size <= 1) {
        val binding = points.firstOrNull() ?: spots.firstOrNull() ?: return
        val node = binding.owner as? SceneObject ?: return
        if (!node.isVisible || node.spatialScope !== scope) return
        val source = node.component(binding.id) as? LightSource ?: return
        scratch.read(source)
        scratch.pose(node)
        visit(scratch)
        return
    }
    extension { SceneLightIndex(this) }.collect(space, eye, frustum, scope, TickHandler.renderFrame, visit)
}

/** A scene owns the index. Cameras and preview scopes share membership, never visibility results. */
internal class SceneLightIndex(private val scene: Scene) : AutoCloseable {
    private class Binding(val node: SceneObject, source: LightSource) {
        val sample = LightSample().also { it.read(source) }
        lateinit var subscription: AutoCloseable
        var lastSample = Long.MIN_VALUE
    }

    private val bindings = HashMap<SceneComponentRef<ComponentOwner>, Binding>()
    private val stable = SpatialIndex<Binding>()
    private val moving = linkedSetOf<Binding>()
    private val membership = scene.onActiveBindingChanged { event ->
        if (event.type == PointLight::class || event.type == SpotLight::class) {
            if (event.active) add(event.binding) else remove(event.binding)
        }
    }
    private val properties = scene.onChanged.register { event ->
        if (event !is SceneChangedEvent.Component || event.change !is ComponentChange.Properties) return@register
        val source = event.owner.component(event.id) as? LightSource ?: return@register
        val binding = bindings[SceneComponentRef(event.owner, event.id)] ?: return@register
        val previousRange = binding.sample.range
        binding.sample.read(source)
        if (previousRange != binding.sample.range) invalidate(binding)
    }

    init {
        scene.activeBindings(PointLight::class).forEach(::add)
        scene.activeBindings(SpotLight::class).forEach(::add)
    }

    private fun add(ref: SceneComponentRef<ComponentOwner>) {
        val node = ref.owner as? SceneObject ?: return
        val source = node.component(ref.id) as? LightSource ?: return
        val binding = Binding(node, source)
        bindings[ref] = binding
        binding.subscription = node.onWorldTransformInvalidated { invalidate(binding) }
        place(binding)
    }

    private fun place(binding: Binding) {
        val sample = binding.sample
        sample.pose(binding.node)
        stable.place(binding, sample.position, sample.range)
    }

    private fun invalidate(binding: Binding) {
        if (moving.add(binding)) stable.remove(binding)
        binding.lastSample = Long.MIN_VALUE
    }

    private fun remove(ref: SceneComponentRef<ComponentOwner>) {
        val binding = bindings.remove(ref) ?: return
        binding.subscription.close()
        if (!moving.remove(binding)) stable.remove(binding)
    }

    fun collect(
        space: SceneWorldSpace, eye: Vector3dc, frustum: FrustumIntersection, scope: LocalSceneScope?,
        frame: Long, visit: (LightSample) -> Unit,
    ) {
        scene.syncExternalTransformParent()
        fun candidate(binding: Binding) {
            val node = binding.node
            if (node.spatialScope === scope && node.isVisible) visit(binding.sample)
        }

        val entries = moving.iterator()
        while (entries.hasNext()) {
            val binding = entries.next()
            if (binding.lastSample != Long.MIN_VALUE && binding.lastSample != frame) {
                entries.remove()
                place(binding)
            } else {
                if (binding.lastSample == Long.MIN_VALUE) binding.sample.pose(binding.node)
                binding.lastSample = frame
                candidate(binding)
            }
        }
        stable.forEachCandidate(space, eye, frustum, ::candidate)
    }

    override fun close() {
        properties.close()
        membership.close()
        bindings.values.forEach { it.subscription.close() }
        bindings.clear()
        moving.clear()
        stable.clear()
    }
}
