import kotlinx.coroutines.test.runTest
import kotlin.test.*

/** A real script compiled through the story plugin: the author-declared plan and saved-variable APIs survive the lowering. */
class StageJumpTest : StageTest() {
    @Test
    fun `compiled target plan applies a required effect before entering and preserves saved variables across restart`() = runTest {
        val world = world("authorJump", SCRIPT)
        val handle = world.launch("main")
        val target = handle.jumpTargets.single()
        assertEquals("arrival", target.stage)
        val jump = handle.jump(target)
        world.settle()
        assertTrue(jump.await().succeeded)
        assertEquals(listOf("forward", "prepare", "arrival 4"), StageTrace.take())
        assertEquals(setOf("gate"), StageTrace.blocks)
        world.restart()
        assertEquals(listOf("arrival 4"), StageTrace.take())
        assertEquals(setOf("gate"), StageTrace.blocks)
        world.stop()
    }

    @Test
    fun `failed preparation persists paused state across automatic restart checkpoint and can explicitly rewind`() = runTest {
        val world = world("failedAuthorJump", SCRIPT)
        val handle = world.launch("main")
        StageTrace.token = "fail"
        val jump = handle.jump(handle.jumpTargets.single())
        world.settle()
        assertFalse(jump.await().succeeded)
        assertEquals(listOf("forward"), StageTrace.take())
        assertEquals(setOf("gate"), StageTrace.blocks)
        world.restart()
        assertTrue(world.runs["main"]!!.jumpFailure!!.contains("prepare failed"))
        assertTrue(StageTrace.take().isEmpty())
        world.runs["main"]!!.rewind("before")
        world.settle()
        assertNull(world.runs["main"]!!.jumpFailure)
        assertEquals(listOf("undo"), StageTrace.take())
        assertTrue(StageTrace.blocks.isEmpty())
        world.stop()
    }

    private companion object {
        const val SCRIPT = $$"""
            var trust by saved(0)

            @Action
            suspend fun gate() = action {
                val present = capture { "gate" in StageTrace.blocks }
                undo {
                    if (!present) StageTrace.blocks -= "gate"
                    log("undo")
                }
                fastForward { StageTrace.blocks += "gate"; log("forward") }
                perform { StageTrace.blocks += "gate"; log("performed") }
            }

            @State
            suspend fun main() {
                trust = 3
                checkpoint("before", restart = true)
                await("main")
            }

            @PrepareStage("arrival")
            fun beforeArrival(plan: StoryJumpScope) {
                plan.requireBefore("trust") { trust >= 3 }
                plan.fastForward { gate() }
                plan.prepare {
                    check(StageTrace.token != "fail") { "prepare failed" }
                    trust = 4
                    log("prepare")
                }
                plan.requireAfter("gate") { "gate" in StageTrace.blocks }
            }

            @State
            suspend fun arrival() {
                log("arrival ${trust}")
                await("arrival")
            }
        """
    }
}
