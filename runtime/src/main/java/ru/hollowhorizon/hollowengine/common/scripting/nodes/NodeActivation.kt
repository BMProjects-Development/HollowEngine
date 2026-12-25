package ru.hollowhorizon.hollowengine.common.scripting.nodes

import kotlinx.coroutines.*
import net.minecraft.client.Minecraft
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.coroutines.coroutineScope
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.isPhysicalClient

internal fun Scene.nodeScope(): CoroutineScope? =
    extensionOrNull<CoroutineScope>() ?: when (context.side) {
        LogicalSide.SERVER -> nodeExecutor.parentScope(this)
        LogicalSide.CLIENT -> if (isPhysicalClient) Minecraft.getInstance()?.coroutineScope else null
    }

/** A component may be enabled again before its previous children have completed cancellation. */
internal class NodeActivation(
    private val key: NodeKey,
    private var saved: CompoundTag? = null,
    private var entry: String? = null,
) {
    private val coordinator get() = key.owner.scene.scriptCoordinator
    private val widgets = mutableListOf<AutoCloseable>()
    private var running = false
    private var started = false
    private var waitingForHost = false
    private var suspended = false
    private var generation = 0

    fun suspendInstance(script: NodeScript) {
        generation++
        suspended = true
        script.events.deactivate()
        disable(script)
    }

    fun resume(script: NodeScript) {
        if (!suspended) return
        suspended = false
        if (script.isActive) enable(script)
    }

    fun afterStop(script: NodeScript, action: () -> Unit) {
        val scope = checkNotNull(script.scene.nodeScope())
        suspendInstance(script)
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
                if (!script.isDestroyed) resume(script)
            }
        }
    }

    fun attach(script: NodeScript) {
        coordinator.scripts.add(script)
        saved?.let(script::restoreFields)
    }

    fun enable(script: NodeScript) {
        if (suspended) return
        if (script.side == LogicalSide.SERVER && !script.scene.nodeExecutor.isHostReady(script.owner)) {
            waitingForHost = true
            return
        }
        waitingForHost = false
        script.scene.defer {
            if (script.isActive && !script.isDestroyed && !suspended) start(script)
        }
    }

    private fun start(script: NodeScript) {
        coordinator.lifecycle.start(key) {
            if (!script.isActive || script.isDestroyed || script.scene.isClosed || running) return@start
            try {
                val binding = script.binding
                if (binding.stop.completion.isCompleted) binding.renew(checkNotNull(script.scene.nodeScope()))
                val initial = saved
                binding.prepareStop()
                script.announceActivation(entry, initial?.getCompound(SECTIONS))
                initial?.takeIf { it.contains(EXTRAS) }?.let {
                    val context = SerializationContext(binding.server, it.getCompound(EXTRAS))
                    script.onLoadHandlers.forEach { load -> load(context) }
                }
                script.events.activate(binding.scope)
                script.widgetHandlers.mapNotNullTo(widgets) { it() }
                saved = null
                entry = null
                running = true
                started = true
                for (start in script.onStartHandlers) binding.scope.launch {
                    try {
                        start()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        failed(script, failure)
                    }
                }
                coordinator.notifyChanged()
            } catch (failure: Exception) {
                failed(script, failure)
            }
        }
    }

    private fun failed(script: NodeScript, failure: Exception) {
        HollowEngine.LOGGER.error("Cannot activate node '${script.path}'", failure)
        script.events.deactivate()
        disable(script)
    }

    fun ready(script: NodeScript) {
        if (waitingForHost && script.isActive) enable(script)
    }

    fun disable(script: NodeScript) {
        waitingForHost = false
        coordinator.lifecycle.cancelStart(key)
        try {
            widgets.forEach(AutoCloseable::close)
            widgets.clear()
            script.sections.pause()
        } finally {
            running = false
            val binding = script.binding
            if (binding.scope.isActive) coordinator.lifecycle.stop(key, binding.scope.coroutineContext.job, binding.stop.completion)
            coordinator.notifyChanged()
        }
    }

    fun destroy(script: NodeScript) {
        generation++
        if (script.binding.scope.isActive) disable(script)
        coordinator.scripts.remove(script)
        coordinator.notifyChanged()
    }

    fun load(script: NodeScript, tag: CompoundTag) {
        saved = tag.copy()
        script.restoreFields(tag)
    }

    fun save(script: NodeScript, tag: CompoundTag) {
        val state = if (!started && saved != null) checkNotNull(saved) else script.persist()
        for (name in listOf(EXTRAS, SECTIONS)) {
            if (!state.getCompound(name).isEmpty) tag.put(name, state.getCompound(name).copy())
        }
    }
}
