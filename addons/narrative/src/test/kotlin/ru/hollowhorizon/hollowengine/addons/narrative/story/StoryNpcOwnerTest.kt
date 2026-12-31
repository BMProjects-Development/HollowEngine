package ru.hollowhorizon.hollowengine.addons.narrative.story

import kotlinx.coroutines.*
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.MinecraftServer
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.npcs.actions.*
import kotlin.test.*

/** The actual StoryRun lifecycle, using generated-entry shaped script fixtures rather than an NPC world. */
@OptIn(ExperimentalCoroutinesApi::class)
class StoryNpcOwnerTest {
    @StageScript("test/npc-owner.kts")
    class Fixture(val controller: NpcActionController) {
        val actions = mutableMapOf<String, NpcAction<Nothing>>()
        val owners = mutableMapOf<String, NpcActionOwner>()
        val finishSibling = CompletableDeferred<Unit>()

        @StageEntry("root")
        suspend fun root(args: CompoundTag): Unit = inFrame("root") { run ->
            start(run.name, NpcActionKeys.MOVEMENT)
            run.branch("cancelled", StageLambda0<Unit>(StoryInstances.keyOf(this), "cancelled", CompoundTag()))
            run.branch("sibling", StageLambda0<Unit>(StoryInstances.keyOf(this), "sibling", CompoundTag()))
            awaitCancellation()
        }

        @StageEntry("cancelled")
        suspend fun cancelled(args: CompoundTag): Unit = inFrame("cancelled") { run ->
            start(run.name, NpcActionKeys.LOOK)
            awaitCancellation()
        }

        @StageEntry("sibling")
        suspend fun sibling(args: CompoundTag): Unit = inFrame("sibling") { run ->
            start(run.name, NpcActionKeys.HANDS)
            finishSibling.await()
        }

        private suspend fun start(name: String, key: NpcActionKey) {
            val owner = checkNotNull(currentCoroutineContext()[NpcActionOwner])
            owners[name] = owner
            actions[name] = controller.start(key, owner) { awaitCancellation() }
        }

        private suspend fun inFrame(stage: String, block: suspend (StoryRun) -> Unit) {
            val run = checkNotNull(StoryRun.current())
            val frame = run.enter(this, stage, 0, emptyArray())
            try {
                block(run)
            } finally {
                frame.leave()
            }
        }
    }

    @AfterTest
    fun clear() {
        StoryWaits.clear()
        StoryInstances.clear()
    }

    @Test
    fun `sibling branches own their leases until cancellation or normal completion`() = runTest {
        val owner = object : StoryOwner {
            override val scope: CoroutineScope = backgroundScope
            override val server: MinecraftServer get() = error("no server")
            override val entity: Entity? get() = null
        }
        val controller = NpcActionController(backgroundScope)
        val fixture = Fixture(controller)
        StoryInstances.register(fixture, owner.scope)
        val runs = StoryRuns(owner)
        runs.launch("test", StoryInstances.keyOf(fixture), "root")
        runCurrent()
        assertEquals(3, fixture.owners.size)
        assertEquals(3, fixture.owners.values.toSet().size)
        assertTrue(fixture.owners.values.all { it.priority == NpcActionPriority.STORY && it.job?.isActive == true })
        assertEquals(NpcActionPriority.STORY, controller.holder(NpcActionKeys.LOOK))

        assertFalse(controller.cancel(NpcActionKeys.LOOK, NpcActionOwner.SCRIPT))
        runs.find("test/cancelled")!!.stop()
        runCurrent()
        val stale = controller.start(NpcActionKeys.LOOK, fixture.owners.getValue("cancelled")) { fail("cancelled story acted") }
        runCurrent()
        assertFalse(stale.isActive)
        assertNull(controller.holder(NpcActionKeys.LOOK))
        assertEquals(NpcActionPriority.STORY, controller.holder(NpcActionKeys.HANDS))
        assertEquals(NpcActionPriority.STORY, controller.holder(NpcActionKeys.MOVEMENT))
        assertTrue(fixture.actions.getValue("sibling").isActive)

        fixture.finishSibling.complete(Unit)
        runCurrent()
        assertNull(controller.holder(NpcActionKeys.HANDS))
        assertEquals(NpcActionPriority.STORY, controller.holder(NpcActionKeys.MOVEMENT))
        runs.stop("test")
        runCurrent()
        assertNull(controller.holder(NpcActionKeys.MOVEMENT))
    }
}
