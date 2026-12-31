package ru.hollowhorizon.hollowengine.common.scripting.nodes

import java.security.MessageDigest
import java.util.UUID
import kotlin.reflect.KClass
import kotlin.script.experimental.api.constructorArgs
import kotlin.script.experimental.api.implicitReceivers
import kotlinx.coroutines.*
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.api.schema.ComponentSchema
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scripting.NODE_SCRIPT_EXTENSION
import ru.hollowhorizon.hollowengine.common.scripting.ScriptFailedEvent
import ru.hollowhorizon.hollowengine.common.scripting.ScriptLoader
import ru.hollowhorizon.hollowengine.common.scripting.annotations.Attach
import ru.hollowhorizon.hollowengine.common.scripting.annotations.ServerSide
import ru.hollowhorizon.hollowengine.common.scripting.cache.ScriptFingerprint
import ru.hollowhorizon.hollowengine.common.scripting.compiling.CompiledScript
import ru.hollowhorizon.hollowengine.common.scripting.reload.ScriptSides
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptId
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptRegistry
import ru.hollowhorizon.hollowengine.common.utils.isPhysicalClient

internal class NodeFactory(
    val script: ScriptId,
    val program: CompiledScript,
    code: String,
) : ComponentFactory<NodeScript> {
    val type = program.type.java.asSubclass(NodeScript::class.java)
    val path = ScriptRegistry.display(script)
    private val receiver = type.getAnnotation(Attach::class.java)?.value
    private val serverOnly = type.isAnnotationPresent(ServerSide::class.java)
    override val version = if (program.isClientSide) code else signature(code, ComponentSchema.forClass(type))

    init {
        require(program.implicitReceiverCount == if (receiver == null) 0 else 1) {
            "Incompatible node receivers for '$path'. Recompile the script."
        }
        check(!serverOnly || !program.isClientSide)
    }

    private fun signature(code: String, schema: ComponentSchema): String {
        val format = buildString {
            append(code)
            for (field in schema.syncedFields) {
                append('|').append(field.key).append(':').append(field.codec?.descriptor?.serialName)
            }
        }
        return MessageDigest.getInstance("SHA-256").digest(format.encodeToByteArray()).toHexString()
    }

    override fun runsOn(side: LogicalSide) = when (side) {
        LogicalSide.CLIENT -> !serverOnly
        LogicalSide.SERVER -> !program.isClientSide
    }

    override fun create(owner: ComponentOwner, id: UUID) = instantiate(owner, id)

    fun instantiate(owner: ComponentOwner, id: UUID, saved: CompoundTag? = null, entry: String? = null): NodeScript {
        val scene = owner.scene
        check(scene.context.runsScripts && runsOn(scene.context.side))
        val host = receiver?.let { checkNotNull(owner.extensionOrNull(it)) { "Missing host ${it.simpleName} for '$path'" } }
        val parent = checkNotNull(scene.nodeScope()) { "No execution scope for '$path'" }
        val scope = CoroutineScope(parent.coroutineContext + scene.context.side + SupervisorJob(parent.coroutineContext.job))
        val binding = NodeBinding(owner, id, scope, saved, entry, script)
        try {
            val result = program.execute<NodeScript> {
                constructorArgs(path, binding)
                if (host != null) implicitReceivers(host)
            }.getOrThrow()
            check(type.isInstance(result)) { "Execution returned a different class than the schema for '$path'" }
            binding.finishDeclarations()
            return result
        } catch (failure: Throwable) {
            scope.cancel()
            if (scene.context.side == LogicalSide.SERVER) ScriptFailedEvent.post(ScriptFailedEvent(script))
            throw failure
        }
    }
}

/** Only discovery and local authoring may compile. Network readers only look up a published descriptor. */
internal object NodeTypes {
    private const val PREFIX = "node/"
    private data class ClientBindingInfo(val script: ScriptId, val version: String)

    // Resource reload publishes a snapshot for both the server tick and client render threads.
    @Volatile
    private var clientBindings = emptyMap<ResourceLocation, ClientBindingInfo>()

    fun key(script: ScriptId): ResourceLocation {
        val path = buildString {
            append(PREFIX)
            for (char in script.qualified) when (char) {
                in 'a'..'z', in '0'..'9', '/', '.', '-' -> append(char)
                else -> append('_').append(char.code.toString(16).padStart(4, '0'))
            }
        }
        return ResourceLocation.fromNamespaceAndPath("hollowengine", path)
    }

    fun isNode(id: String) = id.startsWith("hollowengine:$PREFIX")

    fun lookup(script: ScriptId) = ComponentRegistry.ofOrNull(key(script))

    fun lookup(path: String) = lookup(ScriptRegistry.parse(path))

    fun acceptsEntity(type: ComponentType<*>, entity: Entity, root: SceneObject?): Boolean {
        if (type.factory !is NodeFactory || !type.rules.acceptsType(SceneObject::class)) return false
        if (type.rules.extensions.any { !it.java.isInstance(entity) && root?.extensionOrNull(it) == null }) return false
        return root == null || root.canOfferInEditor(type)
    }

    fun clientVersion(key: ResourceLocation): String? = clientBindings[key]?.version

    fun clientScript(key: ResourceLocation): ScriptId? = clientBindings[key]?.script

    fun clientPath(key: ResourceLocation): String? = clientBindings[key]?.script?.let(ScriptRegistry::display)

    fun prepare(script: ScriptId) =
        publish(script, ScriptFingerprint.compute(script)) { ScriptLoader.compile(script).getOrThrow() }

    @Synchronized
    fun publish(
        script: ScriptId,
        fingerprint: ScriptFingerprint.Fingerprint?,
        compile: () -> CompiledScript,
    ): NodeFactory? {
        require(script.path.endsWith(".$NODE_SCRIPT_EXTENSION"))
        val id = key(script)
        val previous = ComponentRegistry.ofOrNull(id)?.factory as? NodeFactory
        if (previous != null && previous.program.fingerprint == fingerprint) return previous
        if (!isPhysicalClient && ScriptSides.isClientSide(script)) {
            val stamp = fingerprint ?: compile().fingerprint
            clientBindings = clientBindings + (id to ClientBindingInfo(script, requireNotNull(stamp).code))
            if (previous != null) ComponentRegistry.unregister(id)
            return null
        }
        val program = compile()
        require(fingerprint == null || fingerprint == program.fingerprint) { "Stale node artifact: $script" }
        val code = requireNotNull(program.fingerprint) { "Missing node version: $script" }.code
        val factory = NodeFactory(script, program, code)
        @Suppress("UNCHECKED_CAST")
        ComponentRegistry.publish(id, factory.type.kotlin as KClass<NodeScript>, factory)
        clientBindings = if (program.isClientSide) clientBindings + (id to ClientBindingInfo(script, code)) else clientBindings - id
        return factory
    }

    @Synchronized
    fun discover() {
        val available = ScriptRegistry.list(".$NODE_SCRIPT_EXTENSION").toSet()
        val keys = available.mapTo(hashSetOf(), ::key)
        val removed = ComponentRegistry.mapNotNull { holder ->
            val type = holder.value
            type.id.takeIf { type.factory is NodeFactory && it !in keys }
        }
        removed.forEach(ComponentRegistry::unregister)
        clientBindings = clientBindings.filterKeys { it in keys }
        for (id in available) {
            runCatching { prepare(id) }.onFailure { HollowEngine.LOGGER.error("Cannot prepare node '{}'", id, it) }
        }
    }
}
