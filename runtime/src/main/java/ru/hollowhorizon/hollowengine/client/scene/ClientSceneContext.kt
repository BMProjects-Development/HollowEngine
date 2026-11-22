package ru.hollowhorizon.hollowengine.client.scene

import net.minecraft.client.renderer.LightTexture
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.ComponentActivity
import ru.hollowhorizon.hollowengine.common.scene.ComponentOwner
import ru.hollowhorizon.hollowengine.common.scene.Renderable
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.SceneSource
import java.util.IdentityHashMap
import java.util.UUID
import kotlin.reflect.KClass

/** One client-side system instance handles all bindings of its registered type in a scene. */
fun interface SceneComponentSystem {
    /**
     * Starts work on activation, pauses on suspension and releases resources on removal.
     * The system reads current component data from [binding] when it needs it.
     */
    fun onStateChanged(binding: SceneComponentKey, state: ComponentActivity)

    /** Notified when an active binding's component data is replaced in place. */
    fun onValueChanged(binding: SceneComponentKey, value: Any) = Unit
}

/** Submits draw data without advancing simulation. A frame may collect several views. */
interface SceneDrawSystem : SceneComponentSystem {
    val hasDraws: Boolean
    fun collect(frame: RenderFrame, sceneToView: Matrix4fc, light: Int)
}

class ClientSceneContext(
    internal var hostEntity: Entity? = null,
) : SceneContext {
    override val side = LogicalSide.CLIENT
    private var systems: MutableMap<KClass<*>, SceneComponentSystem>? = null
    private var drawSystems: MutableList<SceneDrawSystem>? = null
    private var renderables: LinkedHashMap<SceneComponentKey, Renderable>? = null
    private var sourceMounts: IdentityHashMap<SceneObject, ClientModelMount>? = null

    val hasDraws: Boolean
        get() = drawSystems?.any { it.hasDraws } == true || renderables?.values?.any { it.hasDraws } == true

    @Suppress("UNCHECKED_CAST")
    override fun <T : Any> capability(type: KClass<T>): T? = when (type) {
        Entity::class -> hostEntity as T?
        LivingEntity::class -> (hostEntity as? LivingEntity) as T?
        else -> null
    }

    override fun onComponentStateChanged(owner: ComponentOwner, id: UUID, value: Any, state: ComponentActivity) {
        if (owner !is SceneObject) return
        val key = SceneComponentKey(owner, id)
        val renderable = (value as? Renderable) ?: (owner.componentLifecycle(id) as? Renderable)
        if (renderable != null) {
            if (state == ComponentActivity.ACTIVE) {
                val map = renderables ?: LinkedHashMap<SceneComponentKey, Renderable>().also { renderables = it }
                map[key] = renderable
            } else {
                renderables?.remove(key)
            }
        } else if (state != ComponentActivity.ACTIVE) {
            renderables?.remove(key)
        }

        val type = value::class
        val system = systems?.get(type) ?: run {
            if (state != ComponentActivity.ACTIVE) return
            val create = systemFactories[type] ?: return
            val entries = systems ?: HashMap<KClass<*>, SceneComponentSystem>().also { systems = it }
            create().also {
                entries[type] = it
                if (it is SceneDrawSystem) {
                    val draws = drawSystems ?: ArrayList<SceneDrawSystem>().also { list -> drawSystems = list }
                    draws.add(it)
                }
            }
        }
        system.onStateChanged(key, state)
    }

    override fun onComponentChanged(owner: ComponentOwner, id: UUID, value: Any) {
        if (owner !is SceneObject) return
        val key = SceneComponentKey(owner, id)
        val renderable = (value as? Renderable) ?: (owner.componentLifecycle(id) as? Renderable)
        if (renderable != null) {
            val map = renderables ?: LinkedHashMap<SceneComponentKey, Renderable>().also { renderables = it }
            map[key] = renderable
        } else {
            renderables?.remove(key)
        }
        systems?.get(value::class)?.onValueChanged(key, value)
    }

    override fun onSceneSourceChanged(owner: SceneObject, previous: SceneSource?, next: SceneSource?) {
        if (next is SceneSource.Model) {
            if (previous == next) {
                val existing = sourceMounts?.get(owner)
                if (existing != null && existing.isMounted) {
                    existing.reloadAsset()
                    return
                }
            }
            sourceMounts?.remove(owner)?.close()
            if (owner.isRemoved || owner.scene.isClosed) return
            if (owner.physicalParent?.hasSourceCycle(next) == true) return
            val mount = ClientModelMount.mountOnSource(owner, next.location)
            val map = sourceMounts ?: IdentityHashMap<SceneObject, ClientModelMount>().also { sourceMounts = it }
            map[owner] = mount
        } else if (previous is SceneSource.Model) {
            sourceMounts?.remove(owner)?.close()
        }
    }

    override fun onSceneSourceUnpacked(owner: SceneObject, previous: SceneSource) {
        if (previous is SceneSource.Model) {
            sourceMounts?.remove(owner)?.detachPreservingChildren()
        }
    }

    /** Returns the system initialized for [type] in this scene, if any binding has activated it. */
    fun systemFor(type: KClass<*>): SceneComponentSystem? = systems?.get(type)

    fun collect(frame: RenderFrame, sceneToView: Matrix4fc, light: Int = LightTexture.FULL_BRIGHT) {
        for (system in drawSystems.orEmpty()) {
            if (system.hasDraws) system.collect(frame, sceneToView, light)
        }
        val activeRenderables = renderables ?: return
        for ((key, renderable) in activeRenderables) {
            if (renderable.hasDraws) renderable.collect(key.owner, key.id, frame, sceneToView, light)
        }
    }

    companion object {
        private val systemFactories = HashMap<KClass<*>, () -> SceneComponentSystem>()

        /**
         * Registers a factory on the client thread before creating scenes that use [type].
         * Closing the registration removes the factory. Existing scenes retain their systems until they close.
         */
        fun registerSystem(type: KClass<*>, create: () -> SceneComponentSystem): AutoCloseable {
            require(systemFactories.putIfAbsent(type, create) == null) { "Duplicate scene system for ${type.simpleName}" }
            return AutoCloseable { systemFactories.remove(type, create) }
        }
    }
}
