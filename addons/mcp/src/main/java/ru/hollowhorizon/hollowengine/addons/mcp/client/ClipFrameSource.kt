package ru.hollowhorizon.hollowengine.addons.mcp.client

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select

/** The recorder needs one frame; stopping a later request ends the stream without losing the clip. */
internal fun <T : Any> clipFrameSource(stop: Deferred<Unit>?, capture: suspend () -> T): suspend () -> T? {
    var started = false
    return frame@{
        if (!started || stop == null) {
            started = true
            return@frame capture()
        }
        if (stop.isCompleted) return@frame null
        coroutineScope {
            val pending = async { capture() }
            try {
                select<T?> {
                    stop.onAwait { null }
                    pending.onAwait { it }
                }
            } finally {
                pending.cancelAndJoin()
            }
        }
    }
}
