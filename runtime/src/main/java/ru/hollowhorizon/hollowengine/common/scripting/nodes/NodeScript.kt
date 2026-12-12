package ru.hollowhorizon.hollowengine.common.scripting.nodes

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.SupervisorJob
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.coroutines.dispatcher
import ru.hollowhorizon.hollowengine.common.coroutines.runtimeContext
import ru.hollowhorizon.hollowengine.common.events.factory.EventManager
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.ComponentOwner
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scripting.cache.ScriptFingerprint
import java.util.*
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext

class NodeBinding(
    val owner: ComponentOwner,
    val componentId: UUID,
    scope: CoroutineScope,
    internal val server: MinecraftServer? = owner.scene.context.capability(MinecraftServer::class)
        ?: owner.scene.context.capability(Entity::class)?.server,
    internal val initialTag: CompoundTag? = null,
) {
    internal var fingerprint: ScriptFingerprint.Fingerprint? = null
    var scope = scope
        private set
    private val stopHandlers = mutableListOf<() -> Unit>()
    private var declaring = true
    internal var stop = newStop()
        private set

    internal fun onStop(handler: () -> Unit) {
        if (declaring) stopHandlers += handler
        stop.add(handler)
    }

    internal fun finishDeclarations() {
        declaring = false
    }

    internal fun renew(parent: CoroutineScope) {
        check(stop.completion.isCompleted) { "Previous activation has not stopped" }
        scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext.job))
        stop = newStop()
        stopHandlers.forEach(stop::add)
    }

    private fun newStop(): NodeStop {
        val dispatcher = server?.dispatcher ?: scope.coroutineContext[ContinuationInterceptor] as? CoroutineDispatcher
            ?: error("A node requires an owner dispatcher")
        return NodeStop(scope.coroutineContext.job, dispatcher) { exception ->
            HollowEngine.LOGGER.error("Error in node script onStop handler", exception)
        }.also { server?.runtimeContext?.nodeStops?.track(it.completion) }
    }
}

/**
 * Base class of every `*.node.kts` script. The script body runs as the constructor, so by the time it
 * executes [binding] is already set. Editor delegates restore their values when declared, so the
 * rest of the body sees saved values. The registration handlers ([onStart], [onStop], [onSave],
 * [onLoad], [onUpdate], entity handlers) can attach themselves to this node's [CoroutineScope].
 */
abstract class NodeScript(
    val path: String,
    internal val binding: NodeBinding,
) : Component(), CoroutineScope {
    init {
        bindOwner(binding.owner, binding.componentId)
    }

    val events = EventManager()

    final override fun onEnable() = events.activate(binding.scope)
    final override fun onDisable() = events.deactivate()
    final override fun onDestroy() = events.close()

    override val coroutineContext: CoroutineContext
        get() = binding.scope.coroutineContext

    val server: MinecraftServer get() = checkNotNull(binding.server) { "Node '$path' has no server" }

    /** Shared server scene, held in memory until the server runtime is stopped. */
    val serverScene: Scene get() = server.runtimeContext.scene

    val sceneObject: SceneObject? get() = owner as? SceneObject
    val entity: Entity? get() = owner.scene.context.capability(Entity::class)
    val level: ServerLevel?
        get() = (entity?.level() as? ServerLevel) ?: owner.scene.context.capability(ServerLevel::class)

    internal val onSaveHandlers = mutableListOf<(SerializationContext) -> Unit>()
    internal val onLoadHandlers = mutableListOf<(SerializationContext) -> Unit>()
    internal val onStartHandlers = mutableListOf<suspend CoroutineScope.() -> Unit>()
    internal val sections = NodeSections()

    val editor: NodeEditor = NodeEditor(this)

    /**
     * Keeps [section] with this node under [key], beside the script's own `onSave` data. Register it from
     * [ru.hollowhorizon.hollowengine.common.scripting.ScriptStartedEvent]: the saved value is handed back
     * right after, before `onLoad`.
     */
    fun section(key: String, section: NodeSection) = sections.add(key, section)
}

/** Data an addon stores with a node, see [NodeScript.section]. */
interface NodeSection {
    /** What to write into the node save, or null to write nothing. */
    fun save(): Tag?

    /** Restores what [save] wrote the last time the node was saved. */
    fun load(tag: Tag)
}

class SerializationContext(private val host: MinecraftServer?, val tag: CompoundTag) {
    val server: MinecraftServer get() = checkNotNull(host) { "Node has no server" }
}
