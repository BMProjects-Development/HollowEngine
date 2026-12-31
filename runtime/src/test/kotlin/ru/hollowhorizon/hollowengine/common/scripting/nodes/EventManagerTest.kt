package ru.hollowhorizon.hollowengine.common.scripting.nodes

import kotlinx.coroutines.*
import ru.hollowhorizon.hollowengine.common.events.Event
import ru.hollowhorizon.hollowengine.common.events.factory.EventHandler
import ru.hollowhorizon.hollowengine.common.events.factory.EventManager
import kotlin.test.*

class EventManagerTest {
    private class Hit(val target: Int) : Event

    @Test
    fun filtersBeforeLaunchingAndReusesDeclarationsAcrossActivations() = runBlocking<Unit> {
        val event = EventHandler<Hit>()
        val manager = EventManager()
        val calls = mutableListOf<Int>()
        manager.create(event, filter = { it.target == 1 }) { hit ->
            calls += hit.target
            try {
                awaitCancellation()
            } finally {
                calls += -hit.target
            }
        }
        assertFalse(event.hasListeners)
        repeat(2) {
            manager.activate(this)
            assertFailsWith<IllegalStateException> { manager.activate(this) }
            event.post(Hit(2))
            event.post(Hit(1))
            yield()
            manager.deactivate()
            event.post(Hit(1))
            yield()
            assertFalse(event.hasListeners)
            assertTrue(isActive)
        }
        assertEquals(listOf(1, -1, 1, -1), calls)
        manager.close()
        assertFailsWith<IllegalStateException> { manager.activate(this) }
    }

    @Test
    fun temporarySubscriptionEndsWithItsOwnJob() = runBlocking<Unit> {
        val event = EventHandler<Hit>()
        val manager = EventManager()
        var calls = 0
        manager.subscribe(event) { calls++ }
        manager.activate(this)
        val child = launch(start = CoroutineStart.UNDISPATCHED) {
            event.subscribe(this) { calls++ }
            awaitCancellation()
        }
        event.post(Hit(1))
        child.cancelAndJoin()
        event.post(Hit(1))
        manager.close()
        assertEquals(3, calls)
        assertFalse(event.hasListeners)
    }
}
