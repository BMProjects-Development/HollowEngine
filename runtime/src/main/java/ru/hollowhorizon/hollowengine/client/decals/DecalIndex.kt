package ru.hollowhorizon.hollowengine.client.decals

import org.joml.FrustumIntersection
import org.joml.Vector3dc
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.render.spatial.SpatialIndex
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphsChangedEvent
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import kotlin.math.abs

internal val Scene.hasDecalSources: Boolean
    get() = activeBindings(Decal::class).isNotEmpty() || vfxEffects?.hasParticleDecals == true

internal fun Scene.forEachVisibleDecal(
    space: SceneWorldSpace, eye: Vector3dc, frustum: FrustumIntersection, scope: LocalSceneScope?,
    visit: (SceneObject, Decal, Float) -> Unit,
) {
    val refs = activeBindings(Decal::class)
    if (refs.size <= 1 || scope != null) {
        for (ref in refs) {
            val node = ref.owner as? SceneObject ?: continue
            if (!node.isVisible || node.spatialScope !== scope) continue
            val spec = node.component(ref.id) as? Decal ?: continue
            if (spec.hasMaterial) visit(node, spec, DecalExtents.length(node, spec))
        }
        return
    }
    extension { DecalIndex(this) }.collect(space, eye, frustum, visit)
}

/** Index the local footprint independently of the camera. Automatic depth is a world-space distance. */
private class DecalIndex(private val scene: Scene) : AutoCloseable {
    private class Binding(val node: SceneObject, val spec: Decal) {
        lateinit var subscription: AutoCloseable
        var length: Float? = null
    }

    private val bindings = HashMap<SceneComponentRef<ComponentOwner>, Binding>()
    private val fixed = SpatialIndex<Binding>()
    private val automatic = SpatialIndex<Binding>()
    private val variableAspect = linkedSetOf<Binding>()
    private val dirty = linkedSetOf<Binding>()

    private val membership = scene.onActiveBindingChanged { event ->
        if (event.type == Decal::class) {
            if (event.active) add(event.binding) else remove(event.binding)
        }
    }
    private val properties = scene.onChanged.register { event ->
        if (event is SceneChangedEvent.Component && event.change is ComponentChange.Properties) {
            bindings[SceneComponentRef(event.owner, event.id)]?.let(dirty::add)
        }
    }
    private val materials = ShaderGraphsChangedEvent.register {
        for (binding in bindings.values) if (binding.spec.length == null) dirty += binding
    }

    init {
        scene.activeBindings(Decal::class).forEach(::add)
    }

    private fun add(ref: SceneComponentRef<ComponentOwner>) {
        val node = ref.owner as? SceneObject ?: return
        val spec = node.component(ref.id) as? Decal ?: return
        val binding = Binding(node, spec)
        bindings[ref] = binding
        binding.subscription = node.onWorldTransformInvalidated { dirty += binding }
        dirty += binding
    }

    private fun remove(ref: SceneComponentRef<ComponentOwner>) {
        val binding = bindings.remove(ref) ?: return
        binding.subscription.close()
        dirty.remove(binding)
        unplace(binding)
    }

    private fun unplace(binding: Binding) {
        fixed.remove(binding)
        automatic.remove(binding)
        variableAspect.remove(binding)
    }

    private fun place(binding: Binding) {
        unplace(binding)
        val spec = binding.spec
        val node = binding.node
        if (!spec.hasMaterial) return
        if (spec.length == null && spec.textureInputs().any { it is TextureSource.Output }) {
            binding.length = null
            variableAspect += binding
            return
        }
        val m = node.worldTransform
        val localLength = DecalExtents.length(node, spec)
        binding.length = localLength
        val width = Vector3f.length(m.m00, m.m10, m.m20) * spec.width
        val length = Vector3f.length(m.m02, m.m12, m.m22) * localLength
        val reach = spec.reach
        val depth = if (reach == null) 0f else reach * Vector3f.length(m.m01, m.m11, m.m21)
        val index = if (reach == null) automatic else fixed
        index.place(binding, m.getTranslation(), (width + length) * 0.5f + depth)
    }

    fun collect(
        space: SceneWorldSpace, eye: Vector3dc, frustum: FrustumIntersection,
        visit: (SceneObject, Decal, Float) -> Unit,
    ) {
        scene.syncExternalTransformParent()
        for (binding in dirty) place(binding)
        dirty.clear()
        fun candidate(binding: Binding) {
            val node = binding.node
            if (!node.isVisible || node.spatialScope != null) return
            visit(node, binding.spec, binding.length ?: DecalExtents.length(node, binding.spec))
        }
        val scale = space.scale
        val radiusScale = maxOf(abs(scale.x), abs(scale.y), abs(scale.z))
        fixed.forEachCandidate(space, eye, frustum, radiusScale, 0f, ::candidate)
        automatic.forEachCandidate(space, eye, frustum, radiusScale, DecalGround.SEARCH + DecalGround.PAST_SURFACE, ::candidate)
        variableAspect.forEach(::candidate)
    }

    override fun close() {
        materials.close()
        properties.close()
        membership.close()
        bindings.values.forEach { it.subscription.close() }
        bindings.clear()
        dirty.clear()
        variableAspect.clear()
        fixed.clear()
        automatic.clear()
    }
}
