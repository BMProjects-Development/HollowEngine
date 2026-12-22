package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.coroutines.test.runTest
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.npcs.actions.*
import ru.hollowhorizon.hollowengine.common.models.IkChain
import ru.hollowhorizon.hollowengine.common.scene.pose.ScenePoseEngine
import ru.hollowhorizon.hollowengine.common.utils.math.*
import java.util.UUID
import kotlin.test.*

class ScenePlacementConstraintTest {
    private val types = TestComponentTypes()
    private val world = TestSceneWorld()
    private val hosts = mutableListOf<Host>()

    @BeforeTest
    fun setup() = types.registerConstraints()

    @AfterTest
    fun cleanup() {
        hosts.forEach { it.scene.close() }
        types.close()
    }

    private inner class Host(x: Double = 0.0) {
        var pose = SceneWorldSpace(Vector3d(x, 0.0, 0.0))
        var limit = Double.POSITIVE_INFINITY
        var writes = 0
        val scene = Scene(object : SceneContext by world.context({ pose }) {
            override val movement = SceneMovement { desired, collision ->
                writes++
                val point = Vector3d(desired.position)
                if (collision == SceneCollision.RESPECT) point.x = minOf(point.x, limit)
                desired.copy(position = point).also { pose = it }
            }
        })
        val root = scene.create("model")
        val id = world.register(root)
        val address = SceneAddress.external(id)
        init { hosts += this }
    }

    private fun tick(vararg owners: Host, step: SceneSimulationStep = SceneSimulationStep()) {
        ScenePoseEngine.evaluateAll(owners.map { it.scene }, simulation = step)
    }

    @Test
    fun everyRootMovesOnceAfterTheTargetsMotionAndCollision() {
        val x = 28_000_000.0
        val actor = Host(x)
        val hand = actor.root.create("Hand")
        hand.localTransform.set(TrsTransformF().translate(0.125f, 1f, 0f))
        val cup = Host(x)
        val other = cup.scene.create("other")
        other.localTransform.set(TrsTransformF().translate(0f, 1f, 0f))
        val label = Host(x)
        actor.limit = x + 0.25
        cup.scene.attach(ChildOf(actor.address.child("Hand"), Vec3f(0.125f, 0f, 0f)))
        label.scene.attach(ChildOf(cup.address, Vec3f(0.25f, 0f, 0f)))
        val step = SceneSimulationStep().apply { propose(actor.scene, SceneWorldSpace(Vector3d(x + 10, 0.0, 0.0))) }
        tick(label, cup, actor, cup, step = step)
        assertEquals(Vector3d(x + 0.5, 1.0, 0.0), cup.root.worldPosition())
        assertEquals(Vector3d(x + 0.5, 2.0, 0.0), other.worldPosition())
        assertEquals(x + 0.75, label.pose.position.x)
        repeat(3) { ScenePoseEngine.evaluateAll(hosts.map { it.scene }) }
        assertEquals(listOf(1, 1, 1), hosts.map { it.writes })
        assertEquals(Vec3f.ZERO, cup.root.localTransform.translation)
    }

    @Test
    fun partialInfluenceUsesTheUnconstrainedPoseAndRestoresItAfterDisable() {
        val actor = Host(10.0)
        val cup = Host(2.0)
        val id = cup.scene.attach(ChildOf(actor.address, weight = 0.5f))
        assertTrue(SceneConstraintSolver.hasEffectiveConstraint(cup.scene))
        repeat(4) { tick(cup, actor) }
        assertEquals(6.0, cup.pose.position.x)
        assertEquals(2.0, cup.scene.freePlacement!!.position.x)
        val step = SceneSimulationStep().apply { propose(cup.scene, SceneWorldSpace(Vector3d(4.0, 0.0, 0.0))) }
        tick(actor, cup, step = step)
        assertEquals(7.0, cup.pose.position.x)
        cup.scene.setComponentEnabled(id, false)
        tick(cup)
        assertEquals(4.0, cup.pose.position.x)
        assertFalse(SceneConstraintSolver.hasEffectiveConstraint(cup.scene))
        assertNull(cup.scene.freePlacement)
    }

    @Test
    fun retargetAndReleaseKeepTheAcceptedPoseAndNeverAddTheLocalRootOffset() {
        val actor = Host(10.0)
        val second = Host(25.0)
        second.pose = second.pose.copy(rotation = QuatF(90f.deg, Vec3f.Y_AXIS))
        val cup = Host(3.0)
        cup.root.localTransform.set(TrsTransformF().translate(1f, 0f, 0f))
        cup.limit = 8.0
        val id = cup.scene.attach(ChildOf(actor.address))
        tick(actor, second, cup)
        assertEquals(8.0, cup.pose.position.x)
        cup.limit = Double.POSITIVE_INFINITY
        assertNotNull(ChildOfKeepPose.applyAttachKeepingPose(cup.scene, id, second.address))
        tick(cup, second)
        assertEquals(8.0, cup.pose.position.x, 1e-5)
        assertEquals(9.0, cup.root.worldPosition().x, 1e-5)
        second.pose.position.x += 2.0
        tick(cup, second)
        val before = cup.root.worldPosition()
        assertTrue(ChildOfKeepPose.applyDetachKeepingPose(cup.scene, id, remove = true))
        tick(cup, second)
        assertEquals(3, cup.writes)
        assertEquals(10.0, cup.pose.position.x, 1e-5)
        assertEquals(before, cup.root.worldPosition())
        assertNull(cup.scene.freePlacement)
    }

    @Test
    fun losingABoneOrOwnerReleasesTheBodyWithoutRecreatingTheTarget() {
        val actor = Host(4.0)
        val hand = actor.root.create("hand")
        val cup = Host(1.0)
        val id = cup.scene.attach(ChildOf(actor.address.child("hand")))
        tick(cup, actor)
        assertEquals(4.0, cup.pose.position.x)
        hand.remove()
        tick(cup, actor)
        assertEquals(1.0, cup.pose.position.x)
        assertTrue(actor.root.children.isEmpty())
        cup.scene.setComponent(id, ChildOf(actor.address))
        tick(cup, actor)
        world.unregister(actor.id)
        tick(cup)
        assertEquals(1.0, cup.pose.position.x)
        assertNull(ChildOfKeepPose.computeAttachOffsets(cup.scene, actor.address))
    }

    @Test
    fun aVisualRootDoesNotRelocateTheBody() {
        val actor = Host(2.0)
        val cup = Host(1.0)
        val id = cup.root.attach(ChildOf(actor.address))
        tick(actor, cup)
        assertEquals(2.0, cup.root.worldPosition().x)
        assertNotNull(ChildOfKeepPose.applyDetachKeepingPose(cup.root, id))
        assertEquals(0, cup.writes)
        assertEquals(1.0, cup.pose.position.x)
        assertEquals(2.0, cup.root.worldPosition().x)
    }

    @Test
    fun sceneDescendantsCrossSceneCyclesAndReverseIkAreNotPhysicalTargets() {
        val actor = Host(2.0)
        val hand = actor.root.create("hand")
        val cup = Host(1.0)
        val link = cup.scene.attach(ChildOf(cup.root.address))
        fun assertBlocked() {
            tick(actor, cup)
            assertTrue(SceneConstraintSolver.evaluateScenes(hosts.map { it.scene }).hasCycles)
            assertEquals(0, cup.writes)
        }
        assertBlocked()
        cup.scene.setComponent(link, ChildOf(actor.address.child("hand")))
        val reverse = actor.scene.attach(ChildOf(cup.address))
        assertBlocked()
        actor.scene.detach(reverse)
        val ik = hand.attach(IkChain(target = cup.address))
        assertBlocked()
        hand.detach(ik)
        tick(actor, cup)
        assertEquals(2.0, cup.pose.position.x)
    }

    @Test
    fun boundAttachmentClaimsMovementAndReturnsOnCancellation() = runTest {
        val actor = Host(5.0)
        val cup = Host(1.0)
        val actions = NpcActionController(backgroundScope)
        cup.scene.setExtension(actions)
        val id = UUID.randomUUID()
        val link = assertNotNull(SceneComponentData.encode(ChildOf(actor.address), true))
        val attachment = AnimationAttachment(SceneAddress.scene(), id, link)
        val clip = AnimationAsset(attachments = listOf(attachment))
        val before = SceneWorldData.write(cup.scene, cup.root)
        SceneAnimationBinding.bind(cup.root, clip, mapOf(actor.address to actor.root)).use { binding ->
            assertEquals(NpcActionPriority.CUTSCENE, actions.holder(NpcActionKeys.MOVEMENT))
            assertNull(actions.holder(NpcActionKeys.LOOK))
            binding.evaluate(0.25f)
            assertEquals(0, cup.writes)
            binding.advance(0.1f)
            assertEquals(5.0, cup.pose.position.x)
            assertEquals(before, SceneWorldData.write(cup.scene, cup.root))
            assertEquals(1.0, cup.scene.freePlacement!!.position.x)
        }
        assertNull(actions.holder(NpcActionKeys.MOVEMENT))
        assertEquals(1.0, cup.pose.position.x)
        assertNull(cup.scene.component(id))
    }

    @Test
    fun stagedAttachmentBypassesCollisionsAndKeepsTheFinalHandPose() {
        val actor = Host(10.0)
        actor.root.create("Hand")
        val cup = Host(2.0)
        cup.limit = 4.0
        val link = assertNotNull(SceneComponentData.encode(ChildOf(actor.address.child("Hand")), true))
        val id = UUID.randomUUID()
        val hand = NodeAnimationTrack(target = actor.address.child("Hand"), property = NodeTrackProperty.POSITION,
            curves = listOf(TrackCurve(keys = listOf(CurveKey(0f, 3f)))))
        val clip = AnimationAsset(nodes = listOf(hand), attachments = listOf(
            AnimationAttachment(SceneAddress.scene(), id, link, listOf(AnimationWindow(0.25f, 1f)))))
        SceneAnimationBinding.bind(cup.root, clip, mapOf(actor.address to actor.root)).use { run ->
            run.beginStage(SceneMotionOrigin(SceneWorldSpace.IDENTITY, SceneCollision.IGNORE))
            run.placeAt(0f)
            assertEquals(2.0, cup.pose.position.x)
            run.placeAt(0.5f)
            assertEquals(13.0, cup.pose.position.x)
            run.placeAt(0f)
            assertEquals(2.0, cup.pose.position.x)
            run.placeAt(1f)
            assertEquals(13.0, cup.pose.position.x)
        }
        assertNull(cup.scene.freePlacement)
        assertNull(cup.scene.component(id))
        tick(cup, actor)
        assertEquals(13.0, cup.pose.position.x)
    }

    @Test
    fun holdingAnAngleKeepsBodyControlUntilOnlyTranslationRemains() {
        var pose = SceneWorldSpace(Vector3d())
        val turns = mutableListOf<Boolean>()
        val body = object : TickSceneMovement() {
            override fun apply(request: SceneMove): SceneWorldSpace {
                turns += request.rotates
                return super.apply(request)
            }

            override fun move(desired: SceneWorldSpace, collision: SceneCollision) = desired.also { pose = it }
        }
        Scene(object : SceneContext by world.context({ pose }) {
            override val movement = body
        }).use { scene ->
            val owner = scene.create("obj")
            val hold = TrackCurve(channel = 1, keys = listOf(CurveKey(0f, 90f), CurveKey(1f, 90f)))
            val track = NodeAnimationTrack(property = NodeTrackProperty.ROTATION, curves = listOf(hold), target = SceneAddress.scene())
            val walk = SceneMotion(offset = Vector3d(1.0, 0.0, 0.0), axes = 1)
            SceneAnimationBinding.bind(owner, AnimationAsset(nodes = listOf(track)), emptyMap()).use { binding ->
                binding.advance(0.25f)
                SceneSimulationStep().apply {
                    advance(scene, walk)
                    commit(scene, null)
                }
            }
            SceneSimulationStep().apply {
                advance(scene, walk)
                commit(scene, null)
            }
            assertEquals(listOf(true, false), turns)
            assertEquals(2.0, pose.position.x)
        }
    }

    @Test
    fun boundMotionAndFollowingShareTheSamePhysicalTick() {
        val actor = Host(8.0)
        var pose = SceneWorldSpace(Vector3d(2.0, 0.0, 0.0))
        var writes = 0
        val body = object : TickSceneMovement() {
            override fun move(desired: SceneWorldSpace, collision: SceneCollision): SceneWorldSpace {
                writes++
                pose = desired
                return pose
            }
        }
        Scene(object : SceneContext by world.context({ pose }) {
            override val movement = body
        }).use { scene ->
            val owner = scene.create("obj")
            scene.attach(ChildOf(actor.address, weight = 0.5f))
            val curve = TrackCurve(keys = listOf(CurveKey(0f, 0f, CurveInterpolation.LINEAR), CurveKey(1f, 4f)))
            val track = NodeAnimationTrack(property = NodeTrackProperty.POSITION, curves = listOf(curve), target = SceneAddress.scene())
            SceneAnimationBinding.bind(owner, AnimationAsset(nodes = listOf(track)), emptyMap()).use { binding ->
                binding.advance(0.25f)
                binding.advance(0.25f)
                assertEquals(0, writes)
                val step = SceneSimulationStep()
                repeat(2) { ScenePoseEngine.evaluateAll(listOf(scene, actor.scene), simulation = step) }
                assertEquals(1, writes)
                assertEquals(6.0, pose.position.x)
                assertEquals(4.0, scene.freePlacement!!.position.x)
                assertNull(body.pending)
            }
        }
    }

    @Test
    fun previewMovesTheSharedFrameWithoutTouchingThePhysicalOwner() {
        val actor = Host(8.0)
        Scene(world.context(), SceneMotionPreview()).use { scene ->
            val root = scene.create("body")
            val id = scene.attach(ChildOf(actor.address, weight = 0.5f))
            repeat(3) { ScenePoseEngine.evaluateAll(listOf(scene, actor.scene)) }
            assertEquals(4.0, root.worldPosition().x)
            scene.setComponentEnabled(id, false)
            ScenePoseEngine.evaluateAll(listOf(scene, actor.scene))
            assertEquals(0.0, root.worldPosition().x)
            assertEquals(0, actor.writes)
        }
    }
}
