package ru.hollowhorizon.hollowengine.common.scripting.nodes

import net.minecraft.nbt.CompoundTag
import net.minecraft.server.MinecraftServer
import ru.hollowhorizon.hollowengine.common.coroutines.runtimeContext
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scripting.ScriptContext
import ru.hollowhorizon.hollowengine.common.scripting.ScriptStartedEvent
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptId
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptRegistry

internal fun NodeScript.announceActivation(entry: String?, initial: CompoundTag? = null) = sections.activate(initial) {
    ScriptStartedEvent.post(ScriptStartedEvent(scriptId, this, binding.scope, entry))
}

fun canonicalNodePath(path: String): String = ScriptRegistry.display(ScriptRegistry.parse(path))

/**
 * Starts the server node [path] on the server [Scene], restarting it if it already runs.
 * Unqualified paths resolve in the calling script's namespace via [scriptContext].
 *
 * @param tag the data its `onLoad` handlers receive.
 * @param entry what to start with, see [ScriptStartedEvent.entry].
 */
context(scriptContext: ScriptContext)
fun MinecraftServer.addNode(path: String, tag: CompoundTag? = null, entry: String? = null): Boolean =
    addNode(scriptContext.resolve(path), tag, entry)

fun MinecraftServer.addNode(script: ScriptId, tag: CompoundTag? = null, entry: String? = null): Boolean =
    NodeScriptRuntime.start(runtimeContext.scene, script, tag, entry)

context(scriptContext: ScriptContext)
fun MinecraftServer.removeNode(path: String) {
    removeNode(scriptContext.resolve(path))
}

fun MinecraftServer.removeNode(script: ScriptId) {
    NodeScriptRuntime.detach(runtimeContext.scene, script)
}

internal const val EXTRAS = "extras"
internal const val SECTIONS = "sections"
