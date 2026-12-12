package ru.hollowhorizon.hollowengine.common.scripting.nodes

import kotlinx.coroutines.*
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.MinecraftServer
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.api.schema.schema
import ru.hollowhorizon.hollowengine.common.coroutines.runtimeContext
import ru.hollowhorizon.hollowengine.common.scene.ComponentOwner
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scripting.ScriptFailedEvent
import ru.hollowhorizon.hollowengine.common.scripting.ScriptLoader
import ru.hollowhorizon.hollowengine.common.scripting.ScriptStartedEvent
import ru.hollowhorizon.hollowengine.common.scripting.compiling.CompiledScript
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptRegistry
import java.util.*
import kotlin.script.experimental.api.ScriptEvaluationConfiguration
import kotlin.script.experimental.api.constructorArgs
import kotlin.script.experimental.api.implicitReceivers

/** Serializes this node's `onSave` handlers and registered [NodeSection] entries into NBT. */
internal fun NodeScript.persist(): CompoundTag {
    val serialization = SerializationContext(binding.server, CompoundTag())
    onSaveHandlers.forEach { it(serialization) }
    val savedSections = sections.save()
    return CompoundTag().apply {
        val codec = schema().stateCodec
        if (codec.fields.isNotEmpty()) put(FIELDS, codec.save(this@persist))
        put(EXTRAS, serialization.tag)
        if (!savedSections.isEmpty) put(SECTIONS, savedSections)
    }.copy()
}

internal fun NodeScript.restoreFields(saved: CompoundTag) {
    if (saved.contains(FIELDS)) schema().stateCodec.restore(this, saved.getCompound(FIELDS))
}

/** A node save written by [persist] that holds only the script's own [extras]. */
internal fun nodeSave(extras: CompoundTag?): CompoundTag =
    CompoundTag().apply { extras?.let { put(EXTRAS, it.copy()) } }

/**
 * Compiles [path], binds it to a fresh child scope of [parentScope], runs the script body (which
 * registers its handlers), announces it with [ScriptStartedEvent], then replays the sections and `onLoad`
 * of [saved] and launches `onStart`.
 *
 * The bound [NodeScript] is returned; `null` is returned when compilation is unavailable or fails.
 *
 * @param saved what [persist] wrote for the node.
 * @param entry what to start with, passed on to [ScriptStartedEvent].
 */
internal fun buildNode(
    owner: ComponentOwner,
    componentId: UUID,
    server: MinecraftServer,
    parentScope: CoroutineScope,
    path: String,
    saved: CompoundTag,
    entry: String?,
    receivers: List<Any>,
    compiled: CompiledScript? = null,
): NodeScript? {
    val id = ScriptRegistry.parse(path)
    // Nodes are keyed by their path in the world save, so every spelling of one script has to settle on
    // the same string before anything is registered.
    val canonicalPath = ScriptRegistry.display(id)
    val nodeScope = CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext.job))
    val extras = saved.takeIf { it.contains(EXTRAS) }?.getCompound(EXTRAS)
    val binding = NodeBinding(owner, componentId, nodeScope, server, extras)

    val validate: (CompiledScript) -> Unit = { program ->
        receiverMismatch(program.implicitReceiverCount, owner, receivers)?.let { error(it) }
        binding.fingerprint = program.fingerprint
    }
    val configure: ScriptEvaluationConfiguration.Builder.() -> Unit = {
        constructorArgs(canonicalPath, binding)
        implicitReceivers(*receivers.toTypedArray())
    }
    val script = ScriptLoader.executeCompiled<NodeScript>(id, validate, compiled, configure).onFailure {
        HollowEngine.LOGGER.error("Error while loading $canonicalPath", it)
        nodeScope.cancel()
        ScriptFailedEvent.post(ScriptFailedEvent(id))
    }.getOrNull() ?: return null

    binding.finishDeclarations()
    return runCatching {
        script.restoreFields(saved)
        script.announceActivation(entry, saved.getCompound(SECTIONS))

        extras?.let {
            val context = SerializationContext(server, it)
            script.onLoadHandlers.forEach { load -> load(context) }
        }

        script.awake()
        script.enableNode()
        script
    }.onFailure {
        HollowEngine.LOGGER.error("Error while initializing $canonicalPath", it)
        nodeScope.cancel()
        binding.stop.completion.invokeOnCompletion { script.destroyComponent() }
        ScriptFailedEvent.post(ScriptFailedEvent(id))
    }.getOrNull()
}

private fun NodeScript.announceActivation(entry: String?, initial: CompoundTag? = null) = sections.activate(initial) {
    ScriptStartedEvent.post(ScriptStartedEvent(ScriptRegistry.parse(path), this, binding.scope, entry))
}

private fun NodeScript.enableNode() {
    enableComponent()
    onStartHandlers.forEach { start -> binding.scope.launch { start() } }
}

internal fun NodeScript.resumeNode(parent: CoroutineScope) {
    binding.renew(parent)
    announceActivation(null)
    enableNode()
}

/**
 * Explains a receiver count that will not fit, before the evaluator fails on it with a bare
 * `WrongMethodTypeException`.
 *
 * `@file:Attach` adds an implicit receiver, so an attached script cannot be started as a plain scene
 * node and the other way round. Imported scripts also become constructor parameters, therefore the
 * receiver count comes from the compilation configuration rather than the generated JVM constructor.
 */
private fun receiverMismatch(expected: Int, owner: ComponentOwner, receivers: List<Any>): String? {
    val given = receivers.size
    if (expected == given) return null

    val wantsMore = expected > given
    val hint = when {
        wantsMore && owner is Scene -> "it declares @file:Attach, so attach it to a compatible component owner instead of starting it as a scene node"

        !wantsMore && owner is SceneObject -> "it has no @file:Attach, so start it on the server scene instead of attaching it to a scene object"

        wantsMore -> "it expects more implicit receivers than this owner provides"
        else -> "it expects fewer implicit receivers than this owner provides"
    }
    return "Cannot run node script as ${owner.describe()}: $hint (script expects $expected implicit receivers, this owner supplies $given)"
}

private fun ComponentOwner.describe(): String = when (this) {
    is Scene -> "a server scene node"
    is SceneObject -> {
        val host = scene.context.capability(Entity::class)?.type?.description?.string ?: "scene object '$name'"
        "a node attached to $host"
    }

    else -> "a node attached to ${this::class.simpleName}"
}

/**
 * The spelling a node is stored under. Scripts of the sandbox stay unqualified so world saves written
 * before namespaces existed keep resolving, everything else carries its namespace.
 */
fun canonicalNodePath(path: String): String = ScriptRegistry.display(ScriptRegistry.parse(path))

/**
 * Starts the server node [path] on the server [Scene], restarting it if it already runs.
 *
 * @param tag the data its `onLoad` handlers receive.
 * @param entry what to start with, see [ScriptStartedEvent.entry].
 */
fun MinecraftServer.addNode(path: String, tag: CompoundTag? = null, entry: String? = null) {
    startNode(path, nodeSave(tag), entry, null)
}

internal fun MinecraftServer.startNode(
    path: String,
    saved: CompoundTag,
    entry: String?,
    compiled: CompiledScript?,
): Boolean = NodeScriptRuntime.start(
    owner = runtimeContext.scene,
    path = path,
    saved = saved,
    entry = entry,
    compiled = compiled,
    discardOnFailure = true,
)

fun MinecraftServer.removeNode(path: String) {
    NodeScriptRuntime.detach(runtimeContext.scene, path)
}

private const val FIELDS = "fields"
private const val EXTRAS = "extras"
private const val SECTIONS = "sections"
