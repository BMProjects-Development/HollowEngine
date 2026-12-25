package ru.hollowhorizon.hollowengine.common.scripting.nodes

import kotlinx.coroutines.CoroutineScope
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.common.events.tick.TickEvent
import ru.hollowhorizon.hollowengine.common.time.inWholeTicks
import ru.hollowhorizon.hollowengine.common.time.ticks
import kotlin.time.Duration

/** Runs [block] once when the node starts (after `onLoad` has restored persisted state). */
context(script: NodeScript)
fun onStart(block: suspend CoroutineScope.() -> Unit) {
    script.onStartHandlers += block
}

/** Runs [block] on the owner thread after the node's coroutine scope has finished. */
context(script: NodeScript)
fun onStop(block: () -> Unit) {
    script.binding.onStop(block)
}

/** Registers a handler that writes persistent data into the node's tag on world save. */
context(script: NodeScript)
fun onSave(block: (SerializationContext) -> Unit) {
    script.onSaveHandlers += block
}

/** Registers a handler that reads persistent data back from the node's tag on load. */
context(script: NodeScript)
fun onLoad(block: (SerializationContext) -> Unit) {
    script.onLoadHandlers += block
}

/** Runs [block] once in every [every] of ticks while the node is alive, `20.ticks` or `1.sec` alike. */
context(script: NodeScript)
fun onUpdate(every: Duration = 1.ticks, block: suspend CoroutineScope.() -> Unit) {
    val ticks = every.inWholeTicks
    require(ticks > 0) { "onUpdate interval must last a tick at least, got $every" }
    script.server {
        script.events.create(TickEvent.Server, filter = { TickHandler.serverTick % ticks == 0L }) { block() }
    }
    script.client {
        script.events.create(TickEvent.Client, filter = { TickHandler.clientFrame % ticks == 0L }) { block() }
    }
}
