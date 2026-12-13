package ru.hollowhorizon.hollowengine.common.attachments.sync

import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SceneSyncGuardTest {
    @Test
    fun `defers stale server snapshot while rapid edits are in flight and discards outdated state on final ack`() {
        val guard = SceneSyncGuard()
        val seq1 = guard.nextSequence()
        val seq2 = guard.nextSequence()
        assertTrue(guard.inFlight)

        val snapshot1 = tag("p1")
        assertNull(guard.acknowledge(seq1, serverRevision = 1))
        assertTrue(guard.inFlight)
        assertNull(guard.receiveSync(snapshot1, revision = 1))

        assertNull(guard.acknowledge(seq2, serverRevision = 2))
        assertFalse(guard.inFlight)

        assertNull(guard.receiveSync(snapshot1, revision = 1))

        val snapshot2 = tag("p2")
        assertEquals(snapshot2, guard.receiveSync(snapshot2, revision = 2))
        val snapshot3 = tag("p3")
        assertEquals(snapshot3, guard.receiveSync(snapshot3, revision = 3))
    }

    @Test
    fun `applies newer server snapshot deferred during edit once edits finish`() {
        val guard = SceneSyncGuard()
        val seq1 = guard.nextSequence()

        val externalSnapshot = tag("script_override")
        assertNull(guard.receiveSync(externalSnapshot, revision = 4))

        val applied = assertNotNull(guard.acknowledge(seq1, serverRevision = 2))
        assertEquals("script_override", applied.tree!!.getString("value"))
    }

    @Test
    fun `trailing rejection of pipelined edit does not clobber a newer edit`() {
        val guard = SceneSyncGuard()
        val seq1 = guard.nextSequence()
        val seq2 = guard.nextSequence()

        assertTrue(guard.reject(seq1, serverRevision = 5))
        assertFalse(guard.inFlight)

        val seq3 = guard.nextSequence()
        assertTrue(guard.inFlight)

        assertFalse(guard.reject(seq2, serverRevision = 5))
        assertTrue(guard.inFlight)

        assertNull(guard.acknowledge(seq3, serverRevision = 6))
        assertFalse(guard.inFlight)
    }

    @Test
    fun `timeout flushes deferred snapshot if server never replies`() {
        val guard = SceneSyncGuard()
        guard.nextSequence()
        assertNull(guard.receiveSync(tag("server"), revision = 3))

        repeat(SceneSyncGuard.DEFAULT_TIMEOUT_TICKS - 1) {
            assertNull(guard.tick())
        }
        val flushed = assertNotNull(guard.tick())
        assertEquals("server", flushed.tree!!.getString("value"))
        assertFalse(guard.inFlight)
    }

    @Test
    fun deferredDeltasKeepTheirOrderWithoutRevivingAStaleTree() {
        val guard = SceneSyncGuard()
        val seq = guard.nextSequence()
        val target = SceneAddress(listOf("root"))
        val componentId = UUID.randomUUID()
        fun delta(value: Int) = SceneFieldDelta(target, componentId, "test:profile",
            CompoundTag().apply { putInt("score", value) })
        val first = delta(1)
        val second = delta(2)
        assertNull(guard.receiveSync(tag("old"), 1))
        assertNull(guard.receiveSync(SceneSyncUpdate(fields = listOf(first)), 3))
        assertNull(guard.receiveSync(SceneSyncUpdate(fields = listOf(second)), 4))
        assertEquals(SceneSyncUpdate(fields = listOf(first, second)), guard.acknowledge(seq, 2))
        assertNull(guard.receiveSync(tag("late"), 3))
    }

    private fun tag(value: String): SceneSyncUpdate = SceneSyncUpdate(CompoundTag().apply { putString("value", value) })
}
