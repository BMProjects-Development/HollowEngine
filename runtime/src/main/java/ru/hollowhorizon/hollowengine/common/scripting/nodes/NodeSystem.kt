package ru.hollowhorizon.hollowengine.common.scripting.nodes

import net.minecraft.nbt.CompoundTag
import net.minecraft.server.MinecraftServer
import ru.hollowhorizon.hollowengine.common.coroutines.runtimeContext
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scripting.ScriptStartedEvent
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptRegistry

internal fun NodeScript.announceActivation(entry: String?, initial: CompoundTag? = null) = sections.activate(initial) {
    ScriptStartedEvent.post(ScriptStartedEvent(ScriptRegistry.parse(path), this, binding.scope, entry))
}

fun canonicalNodePath(path: String): String = ScriptRegistry.display(ScriptRegistry.parse(path))

/**
 * Starts the server node [path] on the server [Scene], restarting it if it already runs.
 *
 * @param tag the data its `onLoad` handlers receive.
 * @param entry what to start with, see [ScriptStartedEvent.entry].
 */
fun MinecraftServer.addNode(path: String, tag: CompoundTag? = null, entry: String? = null): Boolean =
    NodeScriptRuntime.start(runtimeContext.scene, path, tag, entry)

fun MinecraftServer.removeNode(path: String) {
    NodeScriptRuntime.detach(runtimeContext.scene, path)
}

internal const val EXTRAS = "extras"
internal const val SECTIONS = "sections"
