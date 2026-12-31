package ru.hollowhorizon.hollowengine.client.scene

import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.LightTexture
import net.minecraft.world.entity.Entity
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.SceneRenderables
import ru.hollowhorizon.hollowengine.client.vfx.ClientVfxBridge
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneOrNull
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

    /** A scene can be constructed before its entity is available. */
    fun onHostChanged() = Unit
}

/** Submits draw data without advancing simulation. A frame may collect several views. */
interface SceneDrawSystem : SceneComponentSystem {
    val hasDraws: Boolean
    fun collect(frame: RenderFrame, sceneToView: Matrix4fc, light: Int)
}

class ClientSceneContext(
    hostEntity: Entity? = null,
    override val preserveUnresolvedBindings: Boolean = false,
    override val runsScripts: Boolean = true,
    private val placement: (() -> SceneWorldSpace)? = null,
) : SceneContext {
    var hostEntity: Entity? = hostEntity
        set(value) {
            if (field === value) return
            field = value
            systems?.values?.toList()?.forEach { it.onHostChanged() }
        }

    override val side = LogicalSide.CLIENT
    override fun <T : Any> extensionOrNull(type: KClass<T>): T? = entityExtension(type, hostEntity, null)
    override val enforcesExtensions: Boolean get() = hostEntity != null

    private var systems: MutableMap<KClass<*>, SceneComponentSystem>? = null
    private var drawSystems: MutableList<SceneDrawSystem>? = null

    init {
        ClientModelMount.ensureClientImporterProvider()
        ClientVfxBridge.install()
    }

    val hasDrawSystems: Boolean
        get() = drawSystems?.any { it.hasDraws } == true

    override fun worldSpace(): SceneWorldSpace {
        placement?.let { return it() }
        val entity = hostEntity?.takeUnless { it.isRemoved } ?: return SceneWorldSpace.IDENTITY
        return SceneWorldSpace.ofEntity(entity, TickHandler.partialTick)
    }

    var externalRoots: Map<UUID, SceneObject> = emptyMap()

    override fun resolveExternalOwner(ownerId: UUID): Scene? {
        externalRoots[ownerId]?.let { return it.scene }
        val level = hostEntity?.level() as? ClientLevel ?: return null
        return level.entitiesForRendering().firstOrNull { !it.isRemoved && it.uuid == ownerId }?.sceneOrNull
    }

    override fun resolveExternalScene(ownerId: UUID): SceneObject? {
        externalRoots[ownerId]?.let { return it }
        val level = hostEntity?.level() as? ClientLevel ?: return null
        for (entity in level.entitiesForRendering()) {
            if (entity.isRemoved || entity.uuid != ownerId) continue
            return entity.sceneObjectOrNull?.takeUnless { it.isRemoved || it.scene.isClosed }
        }
        return null
    }

    override fun onComponentStateChanged(owner: ComponentOwner, id: UUID, value: Any, state: ComponentActivity) {
        val type = ComponentRegistry.canonicalType(value::class)
        hostEntity?.onSceneComponentChanged(type)
        if (owner !is SceneObject) return
        if (value is Renderable) {
            if (state == ComponentActivity.ACTIVE) SceneRenderables.register(owner, id, value)
            else SceneRenderables.unregister(owner, id)
        }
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
        system.onStateChanged(SceneComponentKey(owner, id), state)
    }

    override fun onComponentChanged(component: ComponentHandle, change: ComponentChange) {
        hostEntity?.onSceneComponentChanged(component.type)
        val owner = component.owner as? SceneObject ?: return
        systems?.get(component.type)?.onValueChanged(SceneComponentKey(owner, component.id), component.snapshot())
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
