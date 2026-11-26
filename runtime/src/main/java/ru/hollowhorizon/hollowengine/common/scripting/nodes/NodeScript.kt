package ru.hollowhorizon.hollowengine.common.scripting.nodes

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.job
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.coroutines.dispatcher
import ru.hollowhorizon.hollowengine.common.coroutines.runtimeContext
import ru.hollowhorizon.hollowengine.common.scene.ComponentOwner
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scripting.cache.ScriptFingerprint
import java.util.*
import kotlin.coroutines.CoroutineContext

class NodeBinding(
    val owner: ComponentOwner,
    val componentId: UUID,
    val scope: CoroutineScope,
    internal val server: MinecraftServer = owner.scene.context.capability(MinecraftServer::class)
        ?: owner.scene.context.capability(Entity::class)?.server ?: error("ComponentOwner is not attached to a server"),
    internal val initialTag: CompoundTag? = null,
) {
    internal var fingerprint: ScriptFingerprint.Fingerprint? = null
    internal val stop = NodeStop(scope.coroutineContext.job, server.dispatcher) { exception ->
        HollowEngine.LOGGER.error("Error in node script onStop handler", exception)
    }.also { server.runtimeContext.nodeStops.track(it.completion) }
}

/**
 * Base class of every `*.node.kts` script. The script body runs as the constructor, so by the time it
 * executes [binding] is already set. Persisted delegates restore their values when declared, so the
 * rest of the body sees saved values. The registration handlers ([onStart], [onStop], [onSave],
 * [onLoad], [onUpdate], entity handlers) can attach themselves to this node's [CoroutineScope].
 */
abstract class NodeScript(
    val path: String,
    internal val binding: NodeBinding,
) : CoroutineScope {
    override val coroutineContext: CoroutineContext
        get() = binding.scope.coroutineContext

    val owner: ComponentOwner get() = binding.owner
    val componentId: UUID get() = binding.componentId
    val scene: Scene get() = owner.scene
    val server: MinecraftServer get() = binding.server

    /** Shared server scene, held in memory until the server runtime is stopped. */
    val serverScene: Scene get() = server.runtimeContext.scene

    val sceneObject: SceneObject? get() = owner as? SceneObject
    val entity: Entity? get() = owner.scene.context.capability(Entity::class)
    val level: ServerLevel?
        get() = (entity?.level() as? ServerLevel) ?: owner.scene.context.capability(ServerLevel::class)

    internal val onSaveHandlers = mutableListOf<(SerializationContext) -> Unit>()
    internal val onLoadHandlers = mutableListOf<(SerializationContext) -> Unit>()
    internal val onStartHandlers = mutableListOf<suspend CoroutineScope.() -> Unit>()
    internal val sections = linkedMapOf<String, NodeSection>()

    val editor: NodeEditor = NodeEditor(this)

    /**
     * Keeps [section] with this node under [key], beside the script's own `onSave` data. Register it from
     * [ru.hollowhorizon.hollowengine.common.scripting.ScriptStartedEvent]: the saved value is handed back
     * right after, before `onLoad`.
     */
    fun section(key: String, section: NodeSection) {
        require(sections.putIfAbsent(key, section) == null) { "Node '$path' already has a section '$key'" }
    }
}

/** Data an addon stores with a node, see [NodeScript.section]. */
interface NodeSection {
    /** What to write into the node save, or null to write nothing. */
    fun save(): Tag?

    /** Restores what [save] wrote the last time the node was saved. */
    fun load(tag: Tag)
}

data class SerializationContext(
    val server: MinecraftServer,
    val tag: CompoundTag,
)
