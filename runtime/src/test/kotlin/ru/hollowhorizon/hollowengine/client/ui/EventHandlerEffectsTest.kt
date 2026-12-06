package ru.hollowhorizon.hollowengine.client.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.common.events.Event
import ru.hollowhorizon.hollowengine.common.events.factory.EventHandler
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EventHandlerEffectsTest {
    private data class CounterEvent(val accepted: Boolean) : Event

    @Test
    fun `observe increments on matching events, switches handlers, and unsubscribes on dispose`() {
        val first = EventHandler<CounterEvent>()
        val second = EventHandler<CounterEvent>()
        var active by mutableStateOf<EventHandler<CounterEvent>?>(first)
        var observedSignal = -1

        HollowUiComposition().use { composition ->
            composition.setContent {
                observedSignal = active.observe { it.accepted }
            }
            composition.frameRoot(1L)
            assertEquals(0, observedSignal)
            assertTrue(first.hasListeners)

            first.post(CounterEvent(accepted = false))
            composition.frameRoot(2L)
            assertEquals(0, observedSignal)

            first.post(CounterEvent(accepted = true))
            composition.frameRoot(3L)
            assertEquals(1, observedSignal)

            active = second
            composition.frameRoot(4L)
            assertFalse(first.hasListeners)
            assertTrue(second.hasListeners)
            assertEquals(0, observedSignal)

            second.post(CounterEvent(accepted = true))
            composition.frameRoot(5L)
            assertEquals(1, observedSignal)

            active = null
            composition.frameRoot(6L)
            assertFalse(second.hasListeners)
            assertEquals(0, observedSignal)
        }

        assertFalse(first.hasListeners)
        assertFalse(second.hasListeners)
    }

    @Test
    fun `onEvent keeps listener up to date without re-subscribing and cleans up on dispose`() {
        val handler = EventHandler<CounterEvent>()
        var label by mutableStateOf("first")
        val seen = ArrayList<String>()

        HollowUiComposition().use { composition ->
            composition.setContent {
                val current = label
                handler.onEvent { seen += current }
            }
            composition.frameRoot(1L)
            handler.post(CounterEvent(true))

            label = "second"
            composition.frameRoot(2L)
            handler.post(CounterEvent(true))
        }

        handler.post(CounterEvent(true))
        assertEquals(listOf("first", "second"), seen)
        assertFalse(handler.hasListeners)
    }
}
