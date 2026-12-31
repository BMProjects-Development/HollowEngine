package ru.hollowhorizon.hollowengine.common.scripting

import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.models.internal.v2.RigGroundingState
import ru.hollowhorizon.hollowengine.common.scripting.story.functions.entities.defaultIkId
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SceneScriptingApiTest {
    @Test
    fun `defaultIkId is deterministic per bone name`() {
        assertEquals(defaultIkId("RightHandItem"), defaultIkId("RightHandItem"))
        assertNotEquals(defaultIkId("RightHandItem"), defaultIkId("LeftHandItem"))
    }

    @Test
    fun `RigGroundingState eases IK weight smoothly over render frames and resets when pruned`() {
        val state = RigGroundingState()
        val key = "RightHandItem/test"

        val w1 = state.easeWeight(key, wanted = 1f, seconds = 0.1f, duration = 0.5f, initial = 0f)
        assertTrue(w1 in 0.05f..0.25f, "Expected smooth ramp start, got $w1")

        val wMid = state.easeWeight(key, wanted = 1f, seconds = 0.15f, duration = 0.5f, initial = 0f)
        assertEquals(0.5f, wMid, 0.02f)
        assertEquals(wMid, state.easeWeight(key, wanted = 1f, seconds = 0f, duration = 0.5f))

        val wEnd = state.easeWeight(key, wanted = 1f, seconds = 0.25f, duration = 0.5f, initial = 0f)
        assertEquals(1f, wEnd, 1e-4f)

        val wDownMid = state.easeWeight(key, wanted = 0f, seconds = 0.125f, duration = 0.25f, initial = 0f)
        assertEquals(0.5f, wDownMid, 0.02f)
        val wDownEnd = state.easeWeight(key, wanted = 0f, seconds = 0.125f, duration = 0.25f, initial = 0f)
        assertEquals(0f, wDownEnd, 1e-4f)

        state.easeWeight(key, wanted = 1f, seconds = 0.5f, duration = 0.5f, initial = 0f)
        state.pruneWeights(emptySet())
        val restarted = state.easeWeight(key, wanted = 1f, seconds = 0.1f, duration = 0.5f, initial = 0f)
        assertTrue(restarted < 0.25f, "Expected fresh blend after prune, got $restarted")
    }
}
