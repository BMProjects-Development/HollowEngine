package ru.hollowhorizon.hollowengine.common.scripting.nodes

import ru.hollowhorizon.hollowengine.common.scene.ComponentRegistry
import ru.hollowhorizon.hollowengine.common.scene.ComponentType
import ru.hollowhorizon.hollowengine.common.scripting.cache.ScriptFingerprint.Fingerprint
import ru.hollowhorizon.hollowengine.common.scripting.compiling.CompiledScript
import ru.hollowhorizon.hollowengine.common.scripting.compiling.ScriptResult
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptId
import kotlin.reflect.KClass
import kotlin.script.experimental.api.ScriptEvaluationConfiguration
import kotlin.script.experimental.api.constructorArgs

/** Substitutes only the compiled constructor. The registry, schema and lifecycle are real. */
internal class TestNodeProgram(
    val id: ScriptId,
    override val type: KClass<out NodeScript>,
    override val fingerprint: Fingerprint = Fingerprint("v1", "layout", "runtime"),
    override val implicitReceiverCount: Int = 0,
    override val isClientSide: Boolean = false,
    private val construct: (String, NodeBinding) -> NodeScript,
) : CompiledScript, AutoCloseable {
    override val name = id.path
    val key = NodeTypes.key(id)

    fun publish(): ComponentType<*> {
        check(NodeTypes.publish(id, fingerprint) { this }?.program === this)
        return checkNotNull(ComponentRegistry.ofOrNull(key))
    }

    override fun close() {
        ComponentRegistry.unregister(key)
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T> execute(body: ScriptEvaluationConfiguration.Builder.() -> Unit): Result<T> = runCatching {
        val params = ScriptEvaluationConfiguration(body = body)[ScriptEvaluationConfiguration.constructorArgs]!!
        construct(params[0] as String, params[1] as NodeBinding) as T
    }

    override fun evaluate(body: ScriptEvaluationConfiguration.Builder.() -> Unit): Result<ScriptResult> =
        error("Nodes must be instantiated as components")
}
