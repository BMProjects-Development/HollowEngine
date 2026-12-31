package ru.hollowhorizon.hollowengine.addons.narrative.story

import kotlinx.coroutines.*
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.MinecraftServer
import net.minecraft.world.entity.Entity
import java.util.UUID
import kotlin.test.*

class StoryJumpTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
    private val runs = StoryRuns(object : StoryOwner {
        override val scope: CoroutineScope = this@StoryJumpTest.scope
        override val entity: Entity? = null
        override val server: MinecraftServer get() = error("no server")
    })

    private val fixture = JumpFixture()

    @BeforeTest
    fun setup() = StoryInstances.register(fixture, scope)

    @AfterTest
    fun cleanup() {
        runs.keys.toList().forEach(runs::stop)
        scope.cancel()
        StoryWaits.clear()
        StoryInstances.clear()
    }

    private fun start(): StoryHandle<Unit> = runs.launch("quest", StoryInstances.keyOf(fixture), "initial")

    @Test
    fun `required skipped effect and preparation happen once before target entry`() = runBlocking {
        val handle = start()
        val target = handle.jumpTargets.single()
        assertEquals("target", target.stage)
        val result = handle.jump(target).await()
        assertTrue(result.succeeded)
        assertEquals(listOf("forward", "prepare", "target"), fixture.events)
        assertEquals(1, handle.run.journal.all.size)
        assertTrue(handle.run.journal.all.single().done)
        assertEquals("target", handle.run.frames.single().stage)
    }

    @Test
    fun `failed required effect pauses without entering target and stays paused across save load`() = runBlocking {
        fixture.effectFailure = StoryException("effect failed")
        val handle = start()
        val result = handle.jump(handle.jumpTargets.single()).await()
        assertFalse(result.succeeded)
        assertTrue(result.failure!!.contains("effect failed"))
        assertEquals(listOf("forward"), fixture.events)
        assertFalse(handle.run.journal.all.single().done)
        assertEquals("initial", handle.run.pending.single().stage)
        val saved = runs.save()
        val restored = StoryRuns(runs.owner)
        restored.load(saved)
        assertEquals(handle.jumpFailure, restored["quest"]?.jumpFailure)
        assertEquals(StoryRun.Status.SLEEPING, restored["quest"]?.run?.state)
        restored.wake()
        assertEquals(listOf("forward"), fixture.events)
        restored.stop("quest")
    }

    @Test
    fun `missing entity in required fastForward cannot be treated as completed replay`() = runBlocking {
        fixture.effectFailure = StoryEntityMissing(UUID.randomUUID())
        val handle = start()
        val result = handle.jump(handle.jumpTargets.single()).await()
        assertFalse(result.succeeded)
        assertEquals(listOf("forward"), fixture.events)
        assertEquals("initial", handle.run.pending.single().stage)
    }

    @Test
    fun `failed precondition performs no effect`() = runBlocking {
        fixture.allowed = false
        val handle = start()
        val result = handle.jump(handle.jumpTargets.single()).await()
        assertFalse(result.succeeded)
        assertTrue(result.failure!!.contains("permission"))
        assertTrue(fixture.events.isEmpty())
        assertTrue(handle.run.journal.isEmpty)
    }

    @Test
    fun `action without fastForward does not fall back to ordinary perform during jump`() = runBlocking {
        fixture.withoutForward = true
        val handle = start()
        val result = handle.jump(handle.jumpTargets.single()).await()
        assertFalse(result.succeeded)
        assertTrue(result.failure!!.contains("fastForward"))
        assertTrue(fixture.events.isEmpty())
        assertTrue(handle.run.journal.isEmpty)
    }

    @Test
    fun `failed final fact does not enter the target`() = runBlocking {
        fixture.fact = false
        val handle = start()
        val result = handle.jump(handle.jumpTargets.single()).await()
        assertFalse(result.succeeded)
        assertEquals(listOf("forward", "prepare"), fixture.events)
        assertTrue(result.failure!!.contains("ready"))
    }

    @Test
    fun `stop while preparation suspends prevents later target entry`() = runBlocking {
        fixture.pausePreparation = CompletableDeferred()
        val handle = start()
        val jump = handle.jump(handle.jumpTargets.single())
        assertEquals(listOf("forward"), fixture.events)
        assertTrue(runs.stop("quest"))
        fixture.pausePreparation!!.complete(Unit)
        jump.join()
        assertTrue(jump.isCancelled)
        assertEquals(listOf("forward"), fixture.events)
    }

    @Test
    fun `cancel before dispatch leaves the source run active with no interrupted marker`() = kotlinx.coroutines.test.runTest {
        val delayed = CoroutineScope(kotlinx.coroutines.test.StandardTestDispatcher(testScheduler) + SupervisorJob())
        val owner = object : StoryOwner {
            override val scope = delayed
            override val entity: Entity? = null
            override val server: MinecraftServer get() = error("no server")
        }
        val script = JumpFixture()
        StoryInstances.register(script, delayed)
        val other = StoryRuns(owner)
        try {
            val handle = other.launch("other", StoryInstances.keyOf(script), "initial")
            testScheduler.runCurrent()
            handle.jump(handle.jumpTargets.single()).cancel()
            testScheduler.runCurrent()
            assertNull(handle.jumpFailure)
            assertEquals(StoryRun.Status.RUNNING, handle.run.state)
            assertEquals("initial", handle.run.frames.single().stage)
            assertTrue(handle.jumpTargets.isNotEmpty())
        } finally {
            other.keys.toList().forEach(other::stop)
            delayed.cancel()
            testScheduler.runCurrent()
        }
    }

    @Test
    fun `calling a stage during preparation fails without consuming the old pending stack`() = runBlocking {
        fixture.callStageDuringPrepare = true
        val handle = start()
        val result = handle.jump(handle.jumpTargets.single()).await()
        assertFalse(result.succeeded)
        assertTrue(result.failure!!.contains("cannot run during jump preparation"))
        assertEquals(listOf("forward"), fixture.events)
        assertEquals("initial", handle.run.pending.single().stage)
    }

    @Test
    fun `active-job action cancellation reports a concrete failed requirement`() = runBlocking {
        fixture.effectFailure = CancellationException("preempted")
        val handle = start()
        val result = handle.jump(handle.jumpTargets.single()).await()
        assertFalse(result.succeeded)
        assertTrue(result.failure!!.contains("preempted"))
        assertEquals("initial", handle.run.pending.single().stage)
    }

    @Test
    fun `stop cleans up temporary records created in a late non-cancellable unwind`() = runBlocking {
        fixture.pausePreparation = CompletableDeferred()
        val releaseCleanup = CompletableDeferred<Unit>()
        fixture.releaseCleanup = releaseCleanup
        val handle = start()
        val jump = handle.jump(handle.jumpTargets.single())
        assertTrue(runs.stop("quest"))
        releaseCleanup.complete(Unit)
        jump.join()
        assertEquals(listOf("forward", "late temporary", "undo late temporary"), fixture.events)
        assertFalse(handle.run.journal.all.last().active)
    }

    @Test
    fun `reconcile reads actual effect after interruption instead of repeating it`() = runBlocking {
        val action = StoryActions.all.single { it.method.declaringClass == JumpFixture::class.java && it.id.endsWith(":reconciled") }
        val entry = JournalEntry(0, action.id, "quest", Lifetime.RUN, null, action.encode(arrayOf(fixture)), CompoundTag(), null)
        fixture.effectPresent = true
        val result = StoryActions.resume(entry)
        assertEquals(8, result)
        assertTrue(entry.done)
        assertTrue(fixture.events.isEmpty())
    }

    @Test
    fun `reconcile finishes an absent effect under the existing record`() = runBlocking {
        val action = StoryActions.all.single { it.method.declaringClass == JumpFixture::class.java && it.id.endsWith(":reconciled") }
        val entry = JournalEntry(0, action.id, "quest", Lifetime.RUN, null, action.encode(arrayOf(fixture)), CompoundTag(), null)
        assertEquals(8, StoryActions.resume(entry))
        assertTrue(entry.done)
        assertEquals(listOf("performed"), fixture.events)
    }
}

/** Compiler-shaped entry methods; no compiler is needed to exercise real StoryRun's transition. */
@StageScript("test/jump.kts")
class JumpFixture {
    val events = ArrayList<String>()
    var effectFailure: RuntimeException? = null
    var withoutForward = false
    var allowed = true
    var fact = true
    var effectPresent = false
    var pausePreparation: CompletableDeferred<Unit>? = null
    var releaseCleanup: CompletableDeferred<Unit>? = null
    var callStageDuringPrepare = false

    @StageEntry("initial")
    suspend fun `stage$entry$initial`(args: CompoundTag): Unit = initial()

    suspend fun initial() {
        val frame = StoryFrames.enter(this, "initial", 0, emptyArray())
        try { awaitCancellation() } finally { frame.leave() }
    }

    @StageEntry("target")
    suspend fun `stage$entry$target`(args: CompoundTag): Unit = target()

    suspend fun target() {
        val frame = StoryFrames.enter(this, "target", 0, emptyArray())
        try {
            events += "target"
            awaitCancellation()
        } finally { frame.leave() }
    }

    @PrepareStage("target")
    fun prepareTarget(plan: StoryJumpScope) {
        plan.requireBefore("permission") { allowed }
        plan.fastForward { if (withoutForward) ordinary() else skipped() }
        plan.prepare {
            try {
                pausePreparation?.await()
                if (callStageDuringPrepare) target()
                events += "prepare"
            } finally {
                releaseCleanup?.let { gate ->
                    withContext(NonCancellable) {
                        gate.await()
                        temporary { lateTemporary() }
                    }
                }
            }
        }
        plan.requireAfter("ready") { fact }
    }

    @Action("skipped")
    suspend fun skipped() = action(this) {
        undo {}
        fastForward {
            events += "forward"
            effectFailure?.let { throw it }
        }
        perform { events += "performed" }
    }

    @Action("late-temporary")
    suspend fun lateTemporary() = action(this) {
        undo { events += "undo late temporary" }
        perform { events += "late temporary" }
    }

    @Action("ordinary")
    suspend fun ordinary() = action(this) {
        perform { events += "performed" }
    }

    @Action("reconciled")
    suspend fun reconciled() = action(this) {
        reconcile { if (effectPresent) ActionRecovery.Completed(8) else ActionRecovery.Repeat }
        perform { events += "performed"; 8 }
    }
}
