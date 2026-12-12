package ru.hollowhorizon.hollowengine.client.scene

import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.LightTexture
import net.minecraft.world.entity.Entity
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.BodyComponent
import ru.hollowhorizon.hollowengine.common.colliders.CollidersComponent
import ru.hollowhorizon.hollowengine.common.colliders.EntityColliders
import ru.hollowhorizon.hollowengine.common.entities.EntityBodies
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.*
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
    override val preserveUnresolvedBindings: Boolean = false,
) : SceneContext {
    override val side = LogicalSide.CLIENT
    override val interpolationTick get() = TickHandler.clientFrame
    override val partialTick get() = TickHandler.partialTick
    override val enforcesCapabilities: Boolean get() = hostEntity != null

    private var systems: MutableMap<KClass<*>, SceneComponentSystem>? = null
    private var drawSystems: MutableList<SceneDrawSystem>? = null

    init {
        ClientModelMount.ensureClientImporterProvider()
    }

    val hasDrawSystems: Boolean
        get() = drawSystems?.any { it.hasDraws } == true

    override fun worldSpace(): SceneWorldSpace {
        val entity = hostEntity?.takeUnless { it.isRemoved } ?: return SceneWorldSpace.IDENTITY
        return SceneWorldSpace.ofEntity(entity, TickHandler.partialTick)
    }

    override fun resolveExternalScene(ownerId: UUID): SceneObject? {
        val level = hostEntity?.level() as? ClientLevel ?: return null
        for (entity in level.entitiesForRendering()) {
            if (entity.isRemoved || entity.uuid != ownerId) continue
            return AttachmentRegistry.attachments(entity).sceneObject.takeUnless { it.isRemoved || it.scene.isClosed }
        }
        return null
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T : Any> capability(type: KClass<T>): T? {
        val entity = hostEntity
        if (entity != null && type.java.isInstance(entity)) return entity as T
        return null
    }

    override fun onComponentStateChanged(owner: ComponentOwner, id: UUID, value: Any, state: ComponentActivity) {
        if (owner !is SceneObject) return
        notifyHostEntity(value)
        val key = SceneComponentKey(owner, id)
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
        notifyHostEntity(value)
        systems?.get(value::class)?.onValueChanged(SceneComponentKey(owner, id), value)
    }

    override fun onComponentChanged(owner: ComponentOwner, id: UUID, type: KClass<*>, snapshot: () -> Any) {
        if (owner !is SceneObject) return
        val system = systems?.get(type)
        val affectsEntity = hostEntity != null && (type == BodyComponent::class || type == CollidersComponent::class)
        if (system == null && !affectsEntity) return
        val value = snapshot()
        if (affectsEntity) notifyHostEntity(value)
        system?.onValueChanged(SceneComponentKey(owner, id), value)
    }
    private fun notifyHostEntity(value: Any) {
        val host = hostEntity ?: return
        if (value is BodyComponent) EntityBodies.onComponentsChanged(host)
        if (value is CollidersComponent) EntityColliders.forget(host)
    }

    /** Returns the system initialized for [type] in this scene, if any binding has activated it. */
    fun systemFor(type: KClass<*>): SceneComponentSystem? = systems?.get(type)

    fun collectDrawSystems(frame: RenderFrame, sceneToView: Matrix4fc, light: Int = LightTexture.FULL_BRIGHT) {
        for (system in drawSystems.orEmpty()) {
            if (system.hasDraws) system.collect(frame, sceneToView, light)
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
