package ru.hollowhorizon.hollowengine.common.events.factory

import kotlinx.coroutines.*
import ru.hollowhorizon.hollowengine.common.events.Event

/** Declare once on the owner thread. Each activation gets independent subscriptions and child jobs. */
class EventManager : AutoCloseable {
    private val declarations = mutableListOf<(CoroutineScope) -> Unit>()
    private var active: CoroutineScope? = null
    private var closed = false

    /** Filters run synchronously on the posting thread, before launching the handler. */
    fun <E : Event> create(
        event: EventHandler<E>,
        priority: Int = 0,
        filter: (E) -> Boolean = { true },
        handler: suspend CoroutineScope.(E) -> Unit,
    ) = subscribe(event, priority) { value ->
        if (filter(value)) launch { handler(value) }
    }

    /** For synchronous decisions such as cancellation and extracting an event payload. */
    fun <E : Event> subscribe(
        event: EventHandler<E>,
        priority: Int = 0,
        listener: CoroutineScope.(E) -> Unit,
    ) {
        check(!closed) { "Event manager is closed" }
        val register: (CoroutineScope) -> Unit = { scope ->
            event.subscribe(scope, priority) { value -> scope.listener(value) }
        }
        active?.let(register)
        declarations += register
    }

    fun activate(parent: CoroutineScope) {
        check(!closed && active == null) { "Event manager is closed or already active" }
        parent.ensureActive()
        val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext.job))
        try {
            declarations.forEach { it(scope) }
            active = scope
        } catch (failure: Throwable) {
            scope.cancel()
            throw failure
        }
    }

    fun deactivate() {
        val scope = active ?: return
        active = null
        scope.cancel()
    }

    override fun close() {
        closed = true
        deactivate()
        declarations.clear()
    }
}
