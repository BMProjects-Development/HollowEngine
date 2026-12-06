package ru.hollowhorizon.hollowengine.client.ui

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.common.events.Event
import ru.hollowhorizon.hollowengine.common.events.factory.EventHandler

/**
 * Subscribes [listener] to this [EventHandler] while this composable stays in composition.
 * Safe to call on a nullable handler; unsubscribes automatically on dispose or when the handler changes.
 */
@Composable
fun <T : Event> EventHandler<T>?.onEvent(
    priority: Int = 0,
    listener: (T) -> Unit,
) {
    val currentListener by rememberUpdatedState(listener)
    DisposableEffect(this, priority) {
        val subscription = this@onEvent?.register(priority) { currentListener(it) }
        onDispose { subscription?.close() }
    }
}

/**
 * Observes matching events on this [EventHandler] and returns an invalidation token that increments
 * whenever one fires, suitable for `remember(...)` or `drawBehind(key = ...)` keys.
 */
@Composable
fun <T : Event> EventHandler<T>?.observe(
    filter: (T) -> Boolean = { true },
): Int {
    var signal by remember(this) { mutableIntStateOf(0) }
    onEvent { event ->
        if (filter(event)) signal++
    }
    return signal
}
