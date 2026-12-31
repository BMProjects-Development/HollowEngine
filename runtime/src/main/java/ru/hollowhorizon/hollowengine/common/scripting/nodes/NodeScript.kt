package ru.hollowhorizon.hollowengine.common.scripting.nodes

import java.util.*
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.api.schema.CustomPersistence
import ru.hollowhorizon.hollowengine.common.coroutines.dispatcher
import ru.hollowhorizon.hollowengine.common.coroutines.runtimeContext
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.events.factory.EventManager
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.ComponentOwner
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptId
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptRegistry
import ru.hollowhorizon.hollowengine.common.ui.scene.UiCompatible

class NodeBinding(
    val owner: ComponentOwner,
    val componentId: UUID,
    scope: CoroutineScope,
    internal var initialState: CompoundTag? = null,
    internal val entry: String? = null,
    val scriptId: ScriptId? = null,
) {
    internal val server = owner.scene.extensionOrNull(MinecraftServer::class)
    internal var remoteVersion: String? = null
    var scope = scope
        private set
    private val stopHandlers = mutableListOf<() -> Unit>()
    private var declaring = true
    internal var stop = newStop()
        private set

    internal fun onStop(handler: () -> Unit) {
        if (declaring) stopHandlers += handler else stop.add(handler)
    }

    internal fun finishDeclarations() {
        declaring = false
        initialState = null
    }

    internal fun renew(parent: CoroutineScope) {
        check(stop.completion.isCompleted) { "Previous activation has not stopped" }
        scope = CoroutineScope(parent.coroutineContext + owner.scene.context.side + SupervisorJob(parent.coroutineContext.job))
        stop = newStop()
    }

    internal fun prepareStop() {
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

/** Declare fields and handlers in the script body. The restored owner and references are available in onStart. */
abstract class NodeScript(
    val path: String,
    internal val binding: NodeBinding,
) : Component(), CoroutineScope, CustomPersistence, UiCompatible {
    val scriptId: ScriptId get() = binding.scriptId ?: ScriptRegistry.parse(path)

    val side: LogicalSide get() = binding.owner.scene.context.side

    fun client(block: () -> Unit) {
        if (side == LogicalSide.CLIENT) block()
    }

    fun server(block: () -> Unit) {
        if (side == LogicalSide.SERVER) block()
    }

    internal val activation = NodeActivation(this)
    val events = EventManager()

    final override fun onAwake() {
        activation.attach()
    }

    final override fun onEnable() {
        activation.enable()
    }

    final override fun onDisable() {
        events.deactivate()
        activation.disable()
    }

    final override fun onDestroy() {
        activation.destroy()
        events.close()
    }

    final override fun onSave(tag: CompoundTag) {
        activation.save(tag)
    }

    final override fun onLoad(tag: CompoundTag) {
        activation.load(tag)
    }

    override val coroutineContext: CoroutineContext
        get() = binding.scope.coroutineContext

    val server: MinecraftServer get() = checkNotNull(binding.server) { "Node '$path' has no server" }

    /** Shared server scene, held in memory until the server runtime is stopped. */
    val serverScene: Scene get() = server.runtimeContext.scene

    val entity: Entity? get() = binding.owner.scene.extensionOrNull(Entity::class)
    val level: Level?
        get() = entity?.level() ?: binding.owner.scene.extensionOrNull(Level::class) ?: binding.owner.scene.extensionOrNull(ServerLevel::class)

    internal val onSaveHandlers = mutableListOf<(SerializationContext) -> Unit>()
    internal val onLoadHandlers = mutableListOf<(SerializationContext) -> Unit>()
    internal val onStartHandlers = mutableListOf<suspend CoroutineScope.() -> Unit>()
    internal val sections = NodeSections()
    internal val subscriptions = mutableListOf<() -> AutoCloseable?>()

    /** Declare in the script body. Rebind after each activation and unsubscribe immediately on disable. */
    fun subscribeWhileActive(subscribe: () -> AutoCloseable?) {
        subscriptions += subscribe
    }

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
