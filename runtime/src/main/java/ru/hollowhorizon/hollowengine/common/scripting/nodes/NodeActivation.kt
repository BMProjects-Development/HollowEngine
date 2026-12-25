package ru.hollowhorizon.hollowengine.common.scripting.nodes

import kotlinx.coroutines.*
import net.minecraft.client.Minecraft
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.MinecraftServer
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.coroutines.coroutineScope
import ru.hollowhorizon.hollowengine.common.coroutines.runtimeContext
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scripting.ScriptFailedEvent
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptRegistry
import ru.hollowhorizon.hollowengine.common.utils.isPhysicalClient

internal fun Scene.nodeScope(): CoroutineScope? =
    extensionOrNull<CoroutineScope>() ?: when (context.side) {
        LogicalSide.SERVER -> extensionOrNull<MinecraftServer>()?.runtimeContext?.scope
        LogicalSide.CLIENT -> if (isPhysicalClient) Minecraft.getInstance()?.coroutineScope else null
    }

/** A component may be enabled again before its previous children have completed cancellation. */
internal class NodeActivation(private val script: NodeScript) {
    private val key = NodeKey(
        script.binding.owner, script.path,
        script.binding.componentId.takeIf { ComponentRules.of(script.javaClass).allowMultiple },
    )
    private var saved = script.binding.initialState
    private var entry = script.binding.entry
    private val coordinator get() = key.owner.scene.scriptCoordinator
    private val subscriptions = mutableListOf<AutoCloseable>()
    private var running = false
    private var waitingForHost = false
    private var suspended = false
    private var generation = 0

    fun suspendInstance() {
        generation++
        suspended = true
        script.events.deactivate()
        disable()
    }

    fun resume() {
        if (!suspended) return
        suspended = false
        if (script.isActive) enable()
    }

    fun afterStop(action: () -> Unit) {
        val scope = checkNotNull(script.scene.nodeScope())
        suspendInstance()
        val requested = generation
        val stopped = script.binding.stop.completion
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            stopped.join()
            if (generation != requested || script.isDestroyed || script.scene.isClosed) return@launch
            if (script.owner.component(script.componentId) !== script) return@launch
            try {
                action()
            } catch (failure: Throwable) {
                HollowEngine.LOGGER.error("Cannot replace node '${script.path}'", failure)
                if (!script.isDestroyed) resume()
            }
        }
    }

    fun attach() {
        coordinator.scripts.add(script)
    }

    fun enable() {
        if (suspended) return
        if (!script.scene.context.scriptHostReady) {
            waitingForHost = true
            return
        }
        waitingForHost = false
        script.scene.defer {
            if (script.isActive && !script.isDestroyed && !suspended) start()
        }
    }

    private fun start() {
        coordinator.lifecycle.start(key) {
            if (!script.isActive || script.isDestroyed || script.scene.isClosed || running) return@start
            try {
                val binding = script.binding
                if (binding.stop.completion.isCompleted) binding.renew(checkNotNull(script.scene.nodeScope()))
                val initial = saved
                running = true
                binding.prepareStop()
                script.announceActivation(entry, initial?.getCompound(SECTIONS))
                initial?.takeIf { it.contains(EXTRAS) }?.let {
                    val context = SerializationContext(binding.server, it.getCompound(EXTRAS))
                    script.onLoadHandlers.forEach { load -> load(context) }
                }
                script.events.activate(binding.scope)
                script.subscriptions.mapNotNullTo(subscriptions) { it() }
                saved = null
                entry = null
                for (start in script.onStartHandlers) binding.scope.launch {
                    try {
                        start()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        failed(failure)
                    }
                }
                coordinator.notifyChanged()
            } catch (failure: Exception) {
                failed(failure)
            }
        }
    }

    private fun failed(failure: Exception) {
        HollowEngine.LOGGER.error("Cannot activate node '${script.path}'", failure)
        script.events.deactivate()
        disable()
        if (script.side == LogicalSide.SERVER) ScriptFailedEvent.post(ScriptFailedEvent(ScriptRegistry.parse(script.path)))
    }

    fun ready() {
        if (waitingForHost && script.isActive) enable()
    }

    fun disable() {
        waitingForHost = false
        coordinator.lifecycle.cancelStart(key)
        try {
            while (subscriptions.isNotEmpty()) {
                try {
                    subscriptions.removeLast().close()
                } catch (failure: Exception) {
                    HollowEngine.LOGGER.error("Cannot unsubscribe node '${script.path}'", failure)
                }
            }
            script.sections.pause()
        } finally {
            val binding = script.binding
            if (binding.scope.isActive) {
                if (running) coordinator.lifecycle.stop(key, binding.scope.coroutineContext.job, binding.stop.completion)
                else binding.scope.cancel()
            }
            running = false
            coordinator.notifyChanged()
        }
    }

    fun destroy() {
        generation++
        if (script.binding.scope.isActive) disable()
        coordinator.scripts.remove(script)
        coordinator.notifyChanged()
    }

    fun load(tag: CompoundTag) {
        saved = tag.copy()
        script.editor.restore(tag.getCompound(EXTRAS))
    }

    fun save(tag: CompoundTag) {
        saved?.let {
            tag.merge(it)
            return
        }
        val context = SerializationContext(script.binding.server, CompoundTag())
        script.onSaveHandlers.forEach { it(context) }
        if (!context.tag.isEmpty) tag.put(EXTRAS, context.tag.copy())
        val sections = script.sections.save()
        if (!sections.isEmpty) tag.put(SECTIONS, sections)
    }
}
