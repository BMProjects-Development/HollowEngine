package ru.hollowhorizon.hollowengine.common.scripting

import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptId
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptRegistry

/**
 * Ambient identity of a running script, provided implicitly as a receiver to every compiled script.
 * Unqualified script and story paths resolve in [namespace] instead of falling back to the local sandbox.
 *
 * Intentionally references no Minecraft classes so early mixin compilation can load it safely.
 */
data class ScriptContext(
    val namespace: String,
    val scriptId: ScriptId? = null,
) {
    init {
        require(namespace.isNotBlank()) { "Script namespace must not be blank" }
    }

    /** Resolves [raw] in [namespace], preserving explicit `namespace:path` references. */
    fun resolve(raw: String): ScriptId = ScriptRegistry.resolve(raw, this)

    companion object {
        fun forScript(id: ScriptId): ScriptContext = ScriptContext(id.namespace, id)

        fun forNamespace(namespace: String): ScriptContext = ScriptContext(namespace)

        fun default(): ScriptContext = ScriptContext(ScriptRegistry.projectNamespace ?: ScriptRegistry.ENGINE_NAMESPACE)
    }
}
