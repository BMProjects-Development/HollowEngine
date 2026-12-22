package ru.hollowhorizon.hollowengine.common.npcs.actions

import kotlinx.coroutines.*
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class NpcActionControllerTest {
    @Test
    fun `exclusive control preempts standard actions together and cannot be displaced by another run`() = runTest {
        val controller = NpcActionController(backgroundScope)
        val owner = NpcActionOwner(NpcActionPriority.CUTSCENE)
        val other = NpcActionOwner(NpcActionPriority.CUTSCENE)
        val running = NpcActionKeys.standard.map { key -> controller.start(key) { awaitCancellation() } }
        val custom = controller.start(NpcActionKey("test:custom")) { awaitCancellation() }
        runCurrent()
        controller.takeControl(owner)
        runCurrent()
        assertTrue(running.all { it.status == NpcActionStatus.PREEMPTED })
        assertTrue(custom.isActive)
        assertFailsWith<IllegalStateException> { controller.takeControl(other) }
        for (key in NpcActionKeys.standard) {
            controller.cancel(key)
            assertEquals(NpcActionPriority.CUTSCENE, controller.holder(key))
            val denied = controller.startConcurrent(key, other) { error("must not start") }
            assertFailsWith<Preempted> { denied.await() }
        }
        controller.release(owner)
        controller.takeControl(other)
        controller.release(owner)
        assertTrue(controller.controlledBy(other))
        controller.release(other)
        assertTrue(NpcActionKeys.standard.all { controller.holder(it) == null })
    }

    @Test
    fun `release resumes queued scripts but never replays an obsolete schedule`() = runTest {
        val controller = NpcActionController(backgroundScope)
        val owner = NpcActionOwner(NpcActionPriority.CUTSCENE)
        val started = mutableListOf<String>()
        controller.start(NpcActionKeys.MOVEMENT) { awaitCancellation() }
        suspend fun scheduled() = actingAs(NpcActionPriority.SCHEDULE) {
            controller.queue { controller.act(NpcActionKeys.MOVEMENT) { started += "obsolete" } }
        }
        val old = async { scheduled() }
        runCurrent()
        controller.takeControl(owner)
        val queued = async { controller.queue { controller.act(NpcActionKeys.MOVEMENT) { started += "script" } } }
        runCurrent()
        assertFailsWith<Preempted> { old.await() }
        assertFailsWith<Preempted> { scheduled() }
        assertTrue(started.isEmpty())
        controller.release(owner)
        queued.await()
        assertEquals(listOf("script"), started)
    }

    @Test
    fun `starting an action cancels the previous action in the same channel`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val controller = NpcActionController(CoroutineScope(SupervisorJob() + dispatcher))
        val gate = CompletableDeferred<Unit>()
        val first = controller.start(NpcActionKeys.MOVEMENT) {
            gate.await()
            1
        }

        runCurrent()
        val second = controller.start(NpcActionKeys.MOVEMENT) { 2 }
        runCurrent()

        assertFalse(first.isActive)
        assertEquals(NpcActionStatus.CANCELLED, first.status)
        assertEquals(2, second.await())
        assertEquals(NpcActionStatus.COMPLETED, second.status)
    }

    @Test
    fun `custom action keys run independently`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val controller = NpcActionController(CoroutineScope(SupervisorJob() + dispatcher))
        val movementGate = CompletableDeferred<Unit>()
        val movement = controller.start(NpcActionKeys.MOVEMENT) { movementGate.await() }
        val custom = controller.start(NpcActionKey("test:custom")) { "completed" }

        runCurrent()

        assertEquals("completed", custom.await())
        assertEquals(NpcActionStatus.RUNNING, movement.status)
        movement.cancel()
        runCurrent()
        assertEquals(NpcActionStatus.CANCELLED, movement.status)
    }

    @Test
    fun `cancelling an awaiter cancels the action`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val controller = NpcActionController(CoroutineScope(SupervisorJob() + dispatcher))
        val action = controller.start(NpcActionKeys.MOVEMENT) { awaitCancellation() }
        val awaiter = launch(dispatcher) { action.await() }

        runCurrent()
        awaiter.cancel()
        runCurrent()

        assertFalse(action.isActive)
        assertEquals(NpcActionStatus.CANCELLED, action.status)
    }
    @Test
    fun `concurrent actions on the same channel remain active`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val controller = NpcActionController(CoroutineScope(SupervisorJob() + dispatcher))
        val firstGate = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<Unit>()
        val first = controller.startConcurrent(NpcActionKeys.ANIMATION) { firstGate.await() }
        val second = controller.startConcurrent(NpcActionKeys.ANIMATION) { secondGate.await() }

        runCurrent()

        assertEquals(NpcActionStatus.RUNNING, first.status)
        assertEquals(NpcActionStatus.RUNNING, second.status)
        controller.cancel(NpcActionKeys.ANIMATION)
        runCurrent()
        assertEquals(NpcActionStatus.CANCELLED, first.status)
        assertEquals(NpcActionStatus.CANCELLED, second.status)
    }

    @Test
    fun `releasing an owner cancels its bundles and frees their channels`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val controller = NpcActionController(CoroutineScope(SupervisorJob() + dispatcher))
        val owner = NpcActionOwner(NpcActionPriority.STORY)
        val holding = launch(dispatcher + owner) {
            controller.perform { controller.act(NpcActionKeys.MOVEMENT) { awaitCancellation() } }
        }
        val idle = launch(dispatcher + owner) {
            controller.queue { awaitCancellation() }
        }

        runCurrent()
        assertEquals(NpcActionPriority.STORY, controller.holder(NpcActionKeys.MOVEMENT))
        controller.release(owner)
        runCurrent()

        assertTrue(holding.isCancelled)
        assertTrue(idle.isCancelled)
        assertNull(controller.holder(NpcActionKeys.MOVEMENT))
    }

    @Test
    fun `the end of an owner's job cancels a bundle running elsewhere`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val controller = NpcActionController(CoroutineScope(SupervisorJob() + dispatcher))
        val ownerJob = Job()
        val owner = NpcActionOwner(NpcActionPriority.STORY, ownerJob)
        val bundle = launch(dispatcher + owner) {
            controller.perform { controller.act(NpcActionKeys.MOVEMENT) { awaitCancellation() } }
        }

        runCurrent()
        ownerJob.complete()
        runCurrent()

        assertTrue(bundle.isCancelled)
        assertNull(controller.holder(NpcActionKeys.MOVEMENT))
    }
}
