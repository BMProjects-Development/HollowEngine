package ru.hollowhorizon.hollowengine.common.entities.objects

import net.minecraft.nbt.CompoundTag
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

        // Ack for seq2 arrives before server's tick sends snapshot2: deferred snapshot1 must NOT revert local p2.
        assertNull(guard.acknowledge(seq2, serverRevision = 2))
        assertFalse(guard.inFlight)

        // Late snapshot from rev 1 is still ignored once rev 2 is acknowledged.
        assertNull(guard.receiveSync(snapshot1, revision = 1))

        // Snapshot at rev 2 and subsequent external server edits apply cleanly.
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
        assertEquals("script_override", applied.getString("value"))
    }

    @Test
    fun `trailing rejection of pipelined edit does not clobber a newer edit`() {
        val guard = SceneSyncGuard()
        val seq1 = guard.nextSequence()
        val seq2 = guard.nextSequence()

        assertTrue(guard.reject(seq1, serverRevision = 5))
        assertFalse(guard.inFlight)

        // User starts a new edit before the trailing rejection for seq2 arrives.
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
        assertEquals("server", flushed.getString("value"))
        assertFalse(guard.inFlight)
    }

    private fun tag(value: String): CompoundTag = CompoundTag().apply { putString("value", value) }
}
