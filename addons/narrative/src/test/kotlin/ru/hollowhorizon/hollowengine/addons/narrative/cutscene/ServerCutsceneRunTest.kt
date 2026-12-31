package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import ru.hollowhorizon.hollowengine.common.utils.math.Easing
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.npcs.actions.*
import ru.hollowhorizon.hollowengine.common.playback.TimelineEvent
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import java.util.UUID
import kotlin.test.*

class ServerCutsceneRunTest {
    private val id = UUID.randomUUID()
    private val key = CutsceneLandmark(id, LandmarkKind.NPC)
    private val at = CutsceneBasis(100.0, 60.0, 6.0)
    private fun track(target: SceneAddress, end: Float): NodeAnimationTrack = NodeAnimationTrack(
        target = target, property = NodeTrackProperty.POSITION, curves = listOf(TrackCurve(keys = listOf(
            CurveKey(0f, 0f, CurveInterpolation.LINEAR), CurveKey(1f, end, CurveInterpolation.LINEAR),
        ))),
    )
    private val route = track(SceneAddress.scene(id), 20f)
    private val gesture = track(SceneAddress.external(id, "Hand"), 2f)
    private val scene: CutsceneAsset = CutsceneAsset(animation = AnimationAsset(duration = 1f, nodes = listOf(route, gesture)),
        participants = listOf(key))

    private class Body : SceneContext by SceneContext.SERVER_DATA, AutoCloseable {
        var pose = SceneWorldSpace(Vector3d(35.0, 70.0, 9.0))
        var writes = 0
        override fun worldSpace() = pose
        override val movement = SceneMovement { desired, collision ->
            assertEquals(SceneCollision.IGNORE, collision)
            writes++
            pose = desired
            pose
        }
        val scene = Scene(this)
        val root = scene.create("Smith")
        val hand = root.create("Hand")
        override fun close() = scene.close()
    }

    @Test
    fun `a reference alone stays free and an animated gesture controls all standard actions until release`() = runTest {
        Body().use { smith ->
            Body().use { observer ->
                val witness = UUID.randomUUID()
                val actions = NpcActionController(backgroundScope)
                val other = NpcActionController(backgroundScope)
                smith.scene.setExtension(actions)
                observer.scene.setExtension(other)
                val walk = actions.start(NpcActionKeys.MOVEMENT) { awaitCancellation() }
                val otherWalk = other.start(NpcActionKeys.MOVEMENT) { awaitCancellation() }
                val muted = gesture.copy(target = SceneAddress.external(witness, "Hand"),
                    curves = gesture.curves.map { it.copy(visible = false) })
                val asset = scene.copy(animation = scene.animation.copy(nodes = listOf(gesture, muted)),
                    participants = listOf(key, CutsceneLandmark(witness, LandmarkKind.NPC)))
                fun create() = ServerCutsceneRun(asset, at, false, { mapOf(id to smith.root, witness to observer.root) },
                    { true }, { _, _ -> })
                val released = mutableListOf<UUID>()
                CutsceneParticipantReleased.register { event ->
                    if (event.scene === smith.scene && !actions.isControlled && smith.scene.cutsceneRunId == null)
                        released += event.runId
                }.use {
                    val run = create()
                    run.validate(null)
                    assertNull(smith.scene.extensionOrNull<CutsceneControlled>())
                    assertTrue(walk.isActive)
                    run.tick()
                    val active = assertNotNull(smith.scene.cutsceneRunId)
                    assertTrue(actions.isControlled)
                    assertFalse(walk.isActive)
                    assertNull(observer.scene.extensionOrNull<CutsceneControlled>())
                    assertTrue(otherWalk.isActive)
                    create().use { next ->
                        assertFailsWith<IllegalArgumentException> { next.validate(null) }
                        next.validate(run)
                        run.close()
                        assertEquals(listOf(active), released)
                        next.tick()
                        run.close()
                        assertNotEquals(active, assertNotNull(smith.scene.cutsceneRunId))
                        next.skip()
                    }
                    assertEquals(2, released.size)
                    assertNull(smith.scene.cutsceneRunId)
                    assertTrue(otherWalk.isActive)
                }
            }
        }
    }

    @Test
    fun `failure to interrupt the second actor releases the first actor and both markers`() = runTest {
        Body().use { smith ->
            Body().use { helper ->
                val second = UUID.randomUUID()
                val actions = NpcActionController(backgroundScope)
                val refused = NpcActionController(backgroundScope) { error("interrupted") }
                smith.scene.setExtension(actions)
                helper.scene.setExtension(refused)
                val asset = scene.copy(animation = scene.animation.copy(nodes = listOf(gesture,
                    gesture.copy(target = SceneAddress.external(second, "Hand")))),
                    participants = listOf(key, CutsceneLandmark(second, LandmarkKind.NPC)))
                ServerCutsceneRun(asset, at, false, { mapOf(id to smith.root, second to helper.root) },
                    { true }, { _, _ -> }).use { run ->
                    assertFailsWith<IllegalStateException> { run.tick() }
                    assertEquals(CutsceneResult.FAILED, run.result)
                    assertFalse(actions.isControlled)
                    assertFalse(refused.isControlled)
                    assertNull(smith.scene.cutsceneRunId)
                    assertNull(helper.scene.cutsceneRunId)
                }
            }
        }
    }

    @Test
    fun `a seek blends staged movement and bones together without a teleport and can be interrupted`() {
        Body().use { body ->
            val cuts = mutableListOf<Double>()
            ServerCutsceneRun(scene, at, false, { mapOf(id to body.root) }, { true }, { _, _ -> }).use { run ->
                run.onPlacementCut = { cuts += body.pose.position.x }
                fun checkPose(amount: Float) {
                    assertEquals(100.0 + 20.0 * amount, body.pose.position.x, 1e-5)
                    assertEquals(amount * 2f, body.hand.localTransform.translation.x, 1e-5f)
                }
                run.tick()
                run.seek(.5f, .4f, Easing.easeInQuad)
                checkPose(0f)
                repeat(4) { run.tick() }
                checkPose(.7f * .25f)
                val remote = CutsceneBlend(assertNotNull(run.transition)).clock()
                assertEquals(.25f, remote.weight, 1e-5f)
                run.seek(0f, .2f)
                checkPose(.175f)
                repeat(2) { run.tick() }
                checkPose(.1375f)
                repeat(2) { run.tick() }
                checkPose(.2f)
                assertEquals(listOf(100.0), cuts)
                run.seek(.8f)
                checkPose(.8f)
                assertEquals(2, cuts.size)
            }
        }
    }

    @Test
    fun `placement cuts follow starts seeks wraps and skips without snapping ordinary steps`() {
        Body().use { body ->
            val cuts = mutableListOf<Double>()
            var live = true
            ServerCutsceneRun(scene, at, true, { mapOf(id to body.root) }, { live }, { _, _ -> }).use { run ->
                run.onPlacementCut = { cuts += body.pose.position.x }
                repeat(6) { run.tick() }
                assertEquals(listOf(100.0), cuts)
                run.seek(.75f)
                repeat(5) { run.tick() }
                assertEquals(listOf(100.0, 115.0, 100.0), cuts)
                live = false
                run.seek(.25f)
                live = true
                run.skip()
                assertEquals(listOf(100.0, 115.0, 100.0, 120.0), cuts)
            }
        }
    }

    @Test
    fun `a chunk transition rebinds once at the current time without resetting the route`() {
        Body().use { previous ->
            Body().use { current ->
                var body = previous
                var live = false
                var lookups = 0
                val saves = mutableListOf<Double>()
                ServerCutsceneRun(scene, at, false, {
                    lookups++
                    mapOf(id to body.root)
                }, { live },
                    { _, save -> if (save) saves += body.pose.position.x }).use { run ->
                    assertEquals(0, body.writes)
                    repeat(6) { run.tick() }
                    val oldState = assertNotNull(previous.scene.extensionOrNull<CutsceneControlled>())
                    val runId = assertNotNull(oldState.runId)
                    assertEquals(Vector3d(105.0, 70.0, 9.0), body.pose.position)
                    assertEquals(0f, body.hand.localTransform.translation.x)
                    assertEquals(1, lookups)
                    live = true
                    repeat(5) { run.tick() }
                    assertEquals(1f, body.hand.localTransform.translation.x, 0.0001f)
                    previous.close()
                    body = current
                    run.tick()
                    assertEquals(111.0, current.pose.position.x, 0.0001)
                    assertEquals(runId, current.scene.cutsceneRunId)
                    assertNull(oldState.runId)
                    assertEquals(2, lookups)
                    assertEquals(1, current.writes)
                    live = false
                    run.skip()
                    assertNull(current.scene.cutsceneRunId)
                    assertEquals(CutsceneResult.COMPLETED, run.result)
                    assertEquals(120.0, current.pose.position.x)
                    assertEquals(listOf(120.0), saves)
                }
            }
        }
    }

    @Test
    fun `a long timeline ends or loops on the exact server tick`() {
        val long = scene.copy(animation = scene.animation.copy(duration = 120f))
        for (loop in listOf(false, true)) Body().use { body ->
            ServerCutsceneRun(long, at, loop, { mapOf(id to body.root) }, { false }, { _, _ -> }).use { run ->
                repeat(2400) { run.tick() }
                assertNull(run.result)
                assertEquals(119.95f, run.seconds)
                run.tick()
                assertEquals(if (loop) 0f else 120f, run.seconds)
                assertEquals(if (loop) null else CutsceneResult.COMPLETED, run.result)
                assertEquals(if (loop) 100.0 else 120.0, body.pose.position.x)
            }
        }
    }

    @Test
    fun `cancellation keeps the last pose while natural completion reaches the final key`() {
        for (cancel in listOf(false, true)) Body().use { body ->
            val run = ServerCutsceneRun(scene, at, false, { mapOf(id to body.root) }, { true }, { _, _ -> })
            run.use {
                repeat(11) { run.tick() }
                val accepted = body.pose
                if (cancel) run.close() else repeat(12) { run.tick() }
                assertEquals(if (cancel) accepted.position.x else 120.0, body.pose.position.x)
                assertEquals(if (cancel) CutsceneResult.CANCELLED else CutsceneResult.COMPLETED, run.result)
                assertEquals(0f, body.hand.localTransform.translation.x)
            }
        }
    }

    @Test
    fun `a single stage axis is independent of the initial facing and authored turns compose with the origin`() {
        val facing = QuatF(90f.deg, Vec3f.Y_AXIS)
        val basis = at.copy(rotation = facing)
        Body().use { body ->
            ServerCutsceneRun(scene, basis, false, { mapOf(id to body.root) }, { true }, { _, _ -> }).use { it.skip() }
            assertEquals(35.0, body.pose.position.x, 0.0001)
            assertEquals(-14.0, body.pose.position.z, 0.0001)
            assertEquals(QuatF.IDENTITY, body.pose.rotation)
        }
        Body().use { body ->
            val turn = track(SceneAddress.scene(id), 90f).copy(property = NodeTrackProperty.ROTATION)
            val rotated = scene.copy(animation = scene.animation.copy(nodes = listOf(turn)))
            ServerCutsceneRun(rotated, at, false, { mapOf(id to body.root) }, { true }, { _, _ -> }).use { it.skip() }
            assertEquals(QuatF(90f.deg, Vec3f.X_AXIS).x, body.pose.rotation.x, 0.0001f)
            assertEquals(Vector3d(35.0, 70.0, 9.0), body.pose.position)
        }
    }

    @Test
    fun `a gesture alone has no authority over the body`() {
        Body().use { body ->
            val gestureOnly = scene.copy(animation = scene.animation.copy(nodes = listOf(gesture)))
            ServerCutsceneRun(gestureOnly, at, false, { mapOf(id to body.root) }, { true }, { _, _ -> fail("Unexpected body update") }).use { run ->
                repeat(11) { run.tick() }
                assertEquals(1f, body.hand.localTransform.translation.x, 0.0001f)
                assertEquals(0, body.writes)
            }
        }
    }

    @Test
    fun `a viewer can lose and regain the entity without creating a copy or resetting time`() {
        Scene(SceneContext.CLIENT_DATA).use { client ->
            val actor = client.create("Smith")
            val hand = actor.create("Hand")
            CutsceneRun("test:cutscenes/test.cut", scene, context = SceneContext.CLIENT_DATA, serverDriven = true).use { run ->
                run.advance(0.5f)
                run.rebind(mapOf(id to actor))
                assertEquals(1f, hand.localTransform.translation.x, 0.0001f)
                run.rebind(emptyMap())
                assertEquals(0f, hand.localTransform.translation.x)
                assertTrue(run.root.children.isEmpty())
                run.advance(0.25f)
                run.rebind(mapOf(id to actor))
                assertEquals(1.5f, hand.localTransform.translation.x, 0.0001f)
            }
        }
    }

    @Test
    fun `a shared marker can rewind the clock without firing skipped markers or advancing per viewer`() {
        val markers = listOf(TimelineEvent(0f, "start"), TimelineEvent(0.2f, "again"), TimelineEvent(0.21f, "after"))
        val asset = scene.copy(animation = scene.animation.copy(events = markers))
        Body().use { body ->
            val seen = mutableListOf<String>()
            ServerCutsceneRun(asset, at, false, { mapOf(id to body.root) }, { true }, { _, _ -> }).use { run ->
                run.onMarker = {
                    seen += it.name
                    if (it.name == "again") run.seek(0f)
                }
                repeat(9) {
                    run.tick()
                    repeat(3) { run.plan.centers(run.seconds) }
                }
                assertEquals(listOf("start", "again", "again"), seen)
                assertEquals(8, run.ticks)
                assertEquals(100.0, body.pose.position.x)
                assertEquals(2, run.generation)
            }
        }
    }

    @Test
    fun `viewer interpolation waits for the server and ignores stale reports`() {
        val clock = CutsceneClock()
        assertEquals(0f, clock.advance(10f))
        clock.report(0)
        assertEquals(0.025f, clock.advance(0.5f))
        clock.report(6)
        assertEquals(0.275f, clock.advance(0f))
        clock.report(1)
        assertEquals(0f, clock.advance(0f))
    }
}
